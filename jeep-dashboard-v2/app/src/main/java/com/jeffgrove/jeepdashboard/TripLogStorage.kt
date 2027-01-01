package com.jeffgrove.jeepdashboard

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

object TripLogNames {
    private val formatter = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.US)

    fun base(utcMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "trip_" + formatter.format(Instant.ofEpochMilli(utcMs).atZone(zone))

    fun candidate(base: String, index: Int): String {
        require(index >= 0)
        var remaining = index
        val suffix = StringBuilder()
        while (remaining > 0) {
            remaining--
            suffix.append(('a'.code + remaining % 26).toChar())
            remaining /= 26
        }
        return base + suffix.reverse().toString() + ".tsv"
    }
}

object TripBackupFolder {
    private fun parent(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** A failed query is not treated as an empty directory. */
    fun names(resolver: ContentResolver, tree: Uri): Set<String> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val result = mutableSetOf<String>()
        val column = DocumentsContract.Document.COLUMN_DISPLAY_NAME
        val cursor = resolver.query(children, arrayOf(column), null, null, null)
            ?: throw IOException("Backup folder unavailable")
        cursor.use {
            val index = it.getColumnIndexOrThrow(column)
            while (it.moveToNext()) it.getString(index)?.let(result::add)
        }
        return result
    }

    /** Create a new document only. Never open an existing recording for writing. */
    fun create(resolver: ContentResolver, tree: Uri, filename: String): BufferedWriter {
        check(names(resolver, tree).none { it.equals(filename, ignoreCase = true) }) {
            "Backup filename already exists"
        }
        val document = DocumentsContract.createDocument(resolver, parent(tree), "text/tab-separated-values", filename)
            ?: throw IOException("Could not create backup file")
        val column = DocumentsContract.Document.COLUMN_DISPLAY_NAME
        val actual = resolver.query(document, arrayOf(column), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        if (actual != filename) throw IOException("Backup provider did not preserve the requested filename")
        val stream = resolver.openOutputStream(document, "w") ?: throw IOException("Could not open new backup file")
        return stream.bufferedWriter(Charsets.UTF_8)
    }
}

/** A checked backup destination; only a new file may be opened. */
data class PreparedTripBackup(
    val names: Set<String>,
    val openWriter: (String) -> BufferedWriter
)

object TripBackupStorage {
    /**
     * getExternalFilesDirs creates the app-owned directories without SAF grants.
     * Select only a separate removable, mounted, writable volume; do not mirror
     * the primary emulated storage into itself.
     */
    fun removableDirectory(context: Context, primary: File): File? =
        context.getExternalFilesDirs("trips").filterNotNull().firstOrNull { candidate ->
            runCatching {
                candidate.canonicalFile != primary.canonicalFile &&
                    Environment.isExternalStorageRemovable(candidate) &&
                    Environment.getExternalStorageState(candidate) == Environment.MEDIA_MOUNTED &&
                    candidate.isDirectory && candidate.canWrite()
            }.getOrDefault(false)
        }

    fun fileDestination(directory: File): PreparedTripBackup {
        val names = directory.list()?.toSet() ?: throw IOException("SD backup folder unavailable")
        return PreparedTripBackup(names) { filename ->
            // Atomic create: an existing recording is never opened for writing.
            val currentNames = directory.list() ?: throw IOException("SD backup folder unavailable")
            check(currentNames.none { it.equals(filename, ignoreCase = true) }) { "Backup filename already exists" }
            val file = File(directory, filename)
            check(file.createNewFile()) { "Backup filename already exists" }
            file.bufferedWriter(Charsets.UTF_8)
        }
    }

    fun prepare(context: Context, primary: File, customFolder: Uri?): PreparedTripBackup? {
        val task = FutureTask<PreparedTripBackup?> {
            if (customFolder != null) {
                val resolver = context.contentResolver
                PreparedTripBackup(TripBackupFolder.names(resolver, customFolder)) { filename ->
                    TripBackupFolder.create(resolver, customFolder, filename)
                }
            } else {
                removableDirectory(context, primary)?.let(::fileDestination)
            }
        }
        Thread(task, "jeep-sd-filename-check").apply { isDaemon = true; start() }
        return try {
            task.get(750L, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            task.cancel(true)
            throw IOException("Backup folder could not be checked", e)
        }
    }
}

/** Write a secondary copy away from the UI and primary log. If the provider
 * stalls or fails, the bounded queue prevents it from blocking trip recording.
 */
class SdTripMirror(
    openWriter: () -> BufferedWriter,
    private val report: (String, Boolean) -> Unit
) {
    private val pending = ArrayBlockingQueue<String>(512)
    private val failed = AtomicBoolean(false)
    @Volatile private var finished = false

    private fun failure(message: String) {
        if (failed.compareAndSet(false, true)) report("SD Backup Failed: $message", true)
    }

    init {
        Thread({
            try {
                openWriter().use { out ->
                    if (!failed.get()) report("SD Backup Recording", false)
                    while (!failed.get() && (!finished || pending.isNotEmpty())) {
                        val line = pending.poll(250L, TimeUnit.MILLISECONDS) ?: continue
                        out.write(line)
                        out.flush()
                    }
                }
                if (!failed.get()) report("SD Backup Saved", false)
            } catch (e: Exception) {
                failure(e.message ?: e.javaClass.simpleName)
            }
        }, "jeep-trip-sd-backup").apply { isDaemon = true; start() }
    }

    fun append(line: String) {
        if (!failed.get() && !finished && !pending.offer(line)) failure("Backup storage too slow")
    }

    fun finish() {
        finished = true
    }
}
