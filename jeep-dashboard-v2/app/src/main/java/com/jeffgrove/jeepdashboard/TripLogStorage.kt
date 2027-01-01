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

/** Existing telemetry columns retain their names and relative order. The app
 * version now belongs to the filename; new columns are appended. */
object TripLogSchema {
    val columns = listOf(
        "android_utc", "gps_utc", "elapsed_s", "obd_speed_mph", "gps_speed_mph",
        "trip_speed_mph", "speed_source", "gear", "rpm", "latitude", "longitude",
        "altitude_ft", "coolant_f", "transmission_f", "oil_psi", "battery_v",
        "obd_connected", "motion_state", "distance_mi", "elevation_gain_ft", "elevation_loss_ft",
        "gps_horizontal_accuracy_m", "gps_vertical_accuracy_m", "gps_speed_accuracy_mps",
        "gps_fix_age_ms", "outside_temp_f", "absolute_throttle_pct", "relative_throttle_pct"
    ) + logOnlyFields.map { requireNotNull(it.logOnlyColumn) }
    val header: String get() = columns.joinToString("\t") + "\n"

    fun line(values: List<Any?>): String {
        require(values.size == columns.size) { "Trip log column count mismatch" }
        return values.joinToString("\t") { it?.toString() ?: "" } + "\n"
    }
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
    fun prepareShare(cacheRoot: File, recordings: List<File>, utcMs: Long = System.currentTimeMillis()): File {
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
            if (selected.size == 1) {
                val source = selected.single()
                return source.copyTo(File(staging, source.name), overwrite = false)
            }
            val destination = File(staging, TripLogNames.base(utcMs).replaceFirst("trip_", "trips_") + ".zip")
            val used = mutableSetOf<String>()
            ZipOutputStream(destination.outputStream().buffered()).use { zip ->
                for (file in selected) {
                    var name = file.name
                    val base = name.substringBeforeLast(".")
                    var index = 1
                    while (!used.add(name.lowercase(Locale.ROOT))) {
                        name = TripLogNames.candidate(base, index++)
                    }
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().buffered().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            return destination
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }
}
