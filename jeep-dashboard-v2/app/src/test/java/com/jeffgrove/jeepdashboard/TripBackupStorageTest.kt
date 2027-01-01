package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

// The filename is retained so upgrades replace the obsolete SD backup tests.
class TripLogStorageTest {
    @Test
    fun primaryReservationNeverOverwritesExistingLog() {
        val root = Files.createTempDirectory("trip-recording-test").toFile()
        try {
            val primary = File(root, "primary").apply { mkdirs() }
            val legacy = File(root, "legacy").apply { mkdirs() }
            val base = "trip_2026-12-31_18-30-00"
            val original = File(primary, "$base.tsv").apply { writeText("existing\n") }
            val older = File(legacy, "${base}a.tsv").apply { writeText("legacy\n") }
            val next = TripLogFiles.reserve(primary, base, listOf(primary, legacy))
            assertEquals("${base}b.tsv", next.name)
            assertEquals("existing\n", original.readText())
            assertEquals("legacy\n", older.readText())
            assertEquals(setOf(original, older), TripLogFiles.recordings(listOf(primary, legacy), next).toSet())
            assertEquals(3, TripLogFiles.recordings(listOf(primary, legacy)).size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun singleTsvAndMultiZipPreserveSourceFilesAndHandleDuplicateNames() {
        val root = Files.createTempDirectory("trip-share-test").toFile()
        try {
            val primary = File(root, "primary").apply { mkdirs() }
            val fallback = File(root, "fallback").apply { mkdirs() }
            val cache = File(root, "cache")
            val fileName = "trip_2026-12-31_18-30-00.tsv"
            val first = File(primary, fileName).apply { writeText("a\tb\n1\t2\n") }
            val second = File(fallback, fileName).apply { writeText("a\tb\n3\t4\n") }
            val original = TripLogFiles.prepareShare(cache, listOf(first))
            assertEquals(fileName, original.name)
            assertEquals(first.readText(), original.readText())
            assertNotEquals(first.canonicalPath, original.canonicalPath)
            val archive = TripLogFiles.prepareShare(cache, listOf(first, second))
            assertEquals("zip", archive.extension)
            ZipFile(archive).use { zip ->
                val entries = java.util.Collections.list(zip.entries())
                assertEquals(2, entries.size)
                assertEquals(2, entries.map { it.name.lowercase() }.toSet().size)
                assertEquals(setOf(first.readText(), second.readText()), entries.map {
                    zip.getInputStream(it).bufferedReader().use { reader -> reader.readText() }
                }.toSet())
            }
            assertEquals("a\tb\n1\t2\n", first.readText())
            assertEquals("a\tb\n3\t4\n", second.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun appendedDiagnosticsKeepOriginalTsvOrderAndBlankValues() {
        val original = listOf(
            "android_utc", "gps_utc", "elapsed_s", "obd_speed_mph", "gps_speed_mph",
            "trip_speed_mph", "speed_source", "gear", "rpm", "latitude", "longitude",
            "altitude_ft", "coolant_f", "transmission_f", "oil_psi", "battery_v",
            "obd_connected", "motion_state", "distance_mi", "elevation_gain_ft", "elevation_loss_ft",
            "gps_horizontal_accuracy_m", "gps_vertical_accuracy_m", "gps_speed_accuracy_mps",
            "gps_fix_age_ms", "outside_temp_f"
        )
        val expected = original + listOf("absolute_throttle_pct", "relative_throttle_pct") +
            logOnlyFields.map { requireNotNull(it.logOnlyColumn) }
        assertEquals(expected, TripLogSchema.columns)
        assertEquals(46, TripLogSchema.columns.size)
        assertFalse("app_version" in TripLogSchema.columns)
        assertEquals(45, TripLogSchema.header.count { it == '\t' })
        val values = MutableList<Any?>(46) { null }.apply {
            this[0] = "2027-01-01T02:30:00Z"
            this[27] = 15.1234567
        }
        val row = TripLogSchema.line(values)
        assertEquals(45, row.count { it == '\t' })
        assertTrue(row.endsWith("\t\n"))
        assertTrue(row.contains("15.1234567"))
        assertTrue(runCatching { TripLogSchema.line(values.dropLast(1)) }.isFailure)
    }
}
