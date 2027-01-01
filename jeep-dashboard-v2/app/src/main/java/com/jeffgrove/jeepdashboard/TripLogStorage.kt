package com.jeffgrove.jeepdashboard

import android.content.Context
import android.os.Environment
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object TripLogNames {
    private val formatter = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.US)

    fun base(utcMs: Long, zone: ZoneId = ZoneId.systemDefault(), version: String? = null): String =
        "trip_" + formatter.format(Instant.ofEpochMilli(utcMs).atZone(zone)) +
            (version?.let { "_v" + it } ?: "")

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

/** Preserve the v2.14 primary recording directory and also discover older logs
 * from the internal fallback directory. Never select a removable backup volume. */
fun tripLogDirectories(context: Context): List<File> {
    val privateDirectory = File(context.filesDir, "trips")
    val primary = runCatching {
        context.getExternalFilesDir("trips")?.takeIf {
            !Environment.isExternalStorageRemovable(it) &&
                Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED
        }
    }.getOrNull()
    return listOfNotNull(primary, privateDirectory).distinctBy { it.canonicalPath }
}

object TripLogFiles {
    private fun File.isRecording(): Boolean = isFile &&
        name.startsWith("trip_", ignoreCase = true) && name.endsWith(".tsv", ignoreCase = true)

    fun recordings(directories: List<File>, active: File? = null): List<File> {
        val activePath = active?.canonicalPath
        return directories.flatMap { it.listFiles()?.toList().orEmpty() }
            .filter { it.isRecording() && it.canonicalPath != activePath }
            .distinctBy { it.canonicalPath }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
    }

    /** Atomic reservation; never truncate a recording, including legacy names. */
    fun reserve(directory: File, base: String, directories: List<File>): File {
        check(directory.isDirectory || directory.mkdirs()) { "Trip Log Directory Unavailable" }
        val existing = (directories + directory).flatMap { it.list()?.toList().orEmpty() }
            .map { it.lowercase(Locale.ROOT) }.toSet()
        var index = 0
        while (true) {
            val file = File(directory, TripLogNames.candidate(base, index++))
            if (file.name.lowercase(Locale.ROOT) !in existing && file.createNewFile()) return file
        }
    }

    /** Copies closed recordings to a private cache directory for the Android
     * share sheet. A single file is kept as TSV; a multi-selection is zipped.
     * Original recordings are never modified or deleted. */
    fun prepareShare(cacheRoot: File, recordings: List<File>, format: TelemetryFormat = TelemetryFormat.SIMPLE,
                     utcMs: Long = System.currentTimeMillis()): File {
        val selected = recordings.distinctBy { it.canonicalPath }
        require(selected.isNotEmpty() && selected.all { it.isRecording() && it.canRead() }) {
            "Select Available Trip Recordings"
        }
        check(cacheRoot.isDirectory || cacheRoot.mkdirs()) { "Share Cache Unavailable" }
        // Old copies are disposable; do not touch any original trip directories.
        cacheRoot.listFiles()?.filter {
            it.isDirectory && it.name.startsWith("share-") && utcMs - it.lastModified() > 7L * 86400000L
        }?.forEach { runCatching { it.deleteRecursively() } }
        val staging = Files.createTempDirectory(cacheRoot.toPath(), "share-").toFile()
        try {
            fun exportBase(file: File) = file.nameWithoutExtension + "_" + format.suffix
            fun project(file: File, target: File) {
                file.reader(Charsets.UTF_8).use { source ->
                    target.writer(Charsets.UTF_8).use { destination ->
                        TripLogSchema.project(source, destination, format)
                    }
                }
            }
            if (selected.size == 1) {
                val source = selected.single()
                return File(staging, exportBase(source) + ".tsv").also { project(source, it) }
            }
            val destination = File(staging, TripLogNames.base(utcMs).replaceFirst("trip_", "trips_") +
                "_" + format.suffix + ".zip")
            val used = mutableSetOf<String>()
            ZipOutputStream(destination.outputStream().buffered()).use { zip ->
                for (file in selected) {
                    val base = exportBase(file)
                    var name = base + ".tsv"
                    var index = 1
                    while (!used.add(name.lowercase(Locale.ROOT))) {
                        name = TripLogNames.candidate(base, index++)
                    }
                    val projected = File(staging, name)
                    project(file, projected)
                    zip.putNextEntry(ZipEntry(name))
                    projected.inputStream().buffered().use { it.copyTo(zip) }
                    zip.closeEntry()
                    projected.delete()
                }
            }
            return destination
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }
}
