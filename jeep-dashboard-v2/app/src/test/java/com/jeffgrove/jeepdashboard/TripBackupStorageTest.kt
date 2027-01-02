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
    fun simpleAndFullExportsPreserveSourceFilesAndHandleDuplicateNames() {
        val root = Files.createTempDirectory("trip-share-test").toFile()
        try {
            val primary = File(root, "primary").apply { mkdirs() }
            val fallback = File(root, "fallback").apply { mkdirs() }
            val cache = File(root, "cache")
            val fileName = "trip_2026-12-31_18-30-00.tsv"
            val firstText = "android_utc\trpm\tfuel_rate_gal_per_hr\n1\t820\t1.23\n"
            val secondText = "android_utc\trpm\tfuel_rate_gal_per_hr\n2\t900\t2.34\n"
            val first = File(primary, fileName).apply { writeText(firstText) }
            val second = File(fallback, fileName).apply { writeText(secondText) }
            val simple = TripLogFiles.prepareShare(cache, listOf(first))
            assertEquals("trip_2026-12-31_18-30-00_simple.tsv", simple.name)
            val rows = simple.readLines().map { it.split('\t') }
            assertEquals(TripLogSchema.simpleColumns, rows[0])
            assertEquals("820", rows[1][rows[0].indexOf("engine_rpm")])
            assertEquals("", rows[1][rows[0].indexOf("pitch_deg")])
            assertFalse("fuel_rate_gal_per_hr" in rows[0])
            assertNotEquals(first.canonicalPath, simple.canonicalPath)
            val archive = TripLogFiles.prepareShare(cache, listOf(first, second), TelemetryFormat.FULL)
            assertEquals("zip", archive.extension)
            ZipFile(archive).use { zip ->
                val entries = java.util.Collections.list(zip.entries())
                assertEquals(2, entries.size)
                assertEquals(2, entries.map { it.name.lowercase() }.toSet().size)
                val rates = entries.map {
                    val lines = zip.getInputStream(it).bufferedReader().use { reader -> reader.readLines() }
                    val header = lines[0].split('\t')
                    assertEquals(TripLogSchema.columns, header)
                    lines[1].split('\t')[header.indexOf("fuel_rate_gal_per_hr")]
                }.toSet()
                assertEquals(setOf("1.23", "2.34"), rates)
            }
            assertEquals(firstText, first.readText())
            assertEquals(secondText, second.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun v220PreservesV219PrefixAndSimpleSchema() {
        val simple = listOf("android_utc", "gps_utc", "elapsed_s",
            "distance_mi", "elevation_gain_ft", "elevation_loss_ft",
            "obd_speed_mph", "gps_speed_mph", "gear", "engine_rpm", "motion_state",
            "latitude", "longitude", "altitude_ft", "pitch_deg", "roll_deg",
            "coolant_temp_f", "transmission_temp_f", "oil_pressure_psi", "battery_voltage_v", "outside_air_temp_f",
            "fuel_level_pct", "fuel_used_gal", "avg_fuel_economy_mpg", "obd_connected")
        val fullOnly = listOf("fuel_remaining_gal", "fuel_rate_gal_per_hr", "fuel_pressure_psi",
            "instant_fuel_economy_mpg", "idle_fuel_used_gal",
            "engine_load_pct", "absolute_throttle_pct", "relative_throttle_pct",
            "relative_accelerator_pedal_pct", "actual_engine_torque_pct", "reference_engine_torque_lb_ft",
            "requested_engine_torque_pct", "calculated_engine_torque_lb_ft", "calculated_horsepower_hp",
            "ignition_timing_advance_deg", "engine_runtime_s",
            "intake_air_temp_f", "barometric_pressure_psi", "intake_manifold_pressure_psi",
            "engine_oil_temp_f", "short_term_fuel_trim_bank1_pct", "short_term_fuel_trim_bank2_pct",
            "long_term_fuel_trim_bank1_pct", "long_term_fuel_trim_bank2_pct",
            "catalyst_temp_bank1_sensor1_f", "catalyst_temp_bank2_sensor1_f",
            "trip_speed_mph", "speed_source", "gps_horizontal_accuracy_m", "gps_vertical_accuracy_m",
            "gps_speed_accuracy_mps", "gps_fix_age_ms")
        assertEquals(simple, TripLogSchema.simpleColumns)
        val v220 = listOf(
            "pcm_outside_air_temp_f",
            "transfer_case_status_code", "transfer_case_status", "transfer_case_low_range_ratio",
            "steering_angle_deg", "steering_wheel_angle_deg", "steering_angle_raw",
            "longitudinal_acceleration_mps2", "lateral_acceleration_mps2", "yaw_rate_deg_per_s",
            "longitudinal_acceleration_raw", "lateral_acceleration_raw", "yaw_rate_raw",
            "longitudinal_acceleration_offset_mps2", "lateral_acceleration_offset_mps2", "yaw_rate_offset_deg_per_s",
            "abs_analog_data_hex", "abs_offsets_data_hex", "abs_analog_age_ms", "abs_offsets_age_ms"
        )
        assertEquals(simple + fullOnly + v220, TripLogSchema.columns)
        assertEquals(25, simple.size)
        assertEquals(77, TripLogSchema.columns.distinct().size)
        assertFalse("app_version" in TripLogSchema.columns)
        val values = TripLogSchema.columns.associateWith { null as Any? }.toMutableMap().apply {
            this["android_utc"] = "2027-01-01T02:30:00Z"
            this["relative_throttle_pct"] = 15.1234567
        }
        val row = TripLogSchema.line(values)
        assertEquals(76, row.count { it == '\t' })
        assertTrue(row.endsWith("\t\n"))
        assertTrue(row.contains("15.1234567"))
        assertTrue(runCatching { TripLogSchema.line(values - "gps_fix_age_ms") }.isFailure)
        val output = java.io.StringWriter()
        TripLogSchema.project(java.io.StringReader(TripLogSchema.header + row), output, TelemetryFormat.FULL)
        assertEquals(TripLogSchema.header + row, output.toString())
    }
}
