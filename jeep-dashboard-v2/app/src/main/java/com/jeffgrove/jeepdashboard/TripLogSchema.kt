package com.jeffgrove.jeepdashboard

import java.io.Reader
import java.io.Writer

enum class TelemetryFormat(val label: String, val suffix: String) {
    SIMPLE("Simple", "simple"), FULL("Full", "full")
}

/** v2.19 baseline. Full begins with the entire Simple schema. Keep header
 * names independent of the polling list and add new fields at the end. */
object TripLogSchema {
    val simpleColumns = listOf(
        "android_utc", "gps_utc", "elapsed_s",
        "distance_mi", "elevation_gain_ft", "elevation_loss_ft",
        "obd_speed_mph", "gps_speed_mph", "gear", "engine_rpm", "motion_state",
        "latitude", "longitude", "altitude_ft", "pitch_deg", "roll_deg",
        "coolant_temp_f", "transmission_temp_f", "oil_pressure_psi", "battery_voltage_v", "outside_air_temp_f",
        "fuel_level_pct", "fuel_used_gal", "avg_fuel_economy_mpg", "obd_connected"
    )
    val columns = simpleColumns + listOf(
        "fuel_remaining_gal", "fuel_rate_gal_per_hr", "fuel_pressure_psi",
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
        "gps_speed_accuracy_mps", "gps_fix_age_ms",
        // v2.20: preserve the complete v2.19 Full prefix and Simple schema.
        "pcm_outside_air_temp_f",
        "transfer_case_status_code", "transfer_case_status", "transfer_case_low_range_ratio",
        "steering_angle_deg", "steering_wheel_angle_deg", "steering_angle_raw",
        "longitudinal_acceleration_mps2", "lateral_acceleration_mps2", "yaw_rate_deg_per_s",
        "longitudinal_acceleration_raw", "lateral_acceleration_raw", "yaw_rate_raw",
        "longitudinal_acceleration_offset_mps2", "lateral_acceleration_offset_mps2", "yaw_rate_offset_deg_per_s",
        "abs_analog_data_hex", "abs_offsets_data_hex", "abs_analog_age_ms", "abs_offsets_age_ms"
    )

    private val legacyNames = mapOf(
        "engine_rpm" to "rpm",
        "coolant_temp_f" to "coolant_f",
        "transmission_temp_f" to "transmission_f",
        "oil_pressure_psi" to "oil_psi",
        "battery_voltage_v" to "battery_v",
        "outside_air_temp_f" to "outside_temp_f"
    )

    fun columnsFor(format: TelemetryFormat) = if (format == TelemetryFormat.SIMPLE) simpleColumns else columns
    val header: String get() = columns.joinToString("\t") + "\n"

    fun line(values: Map<String, Any?>): String {
        require(values.keys == columns.toSet()) { "Trip log column names mismatch" }
        return columns.joinToString("\t") { values[it]?.toString() ?: "" } + "\n"
    }

    /** Project existing files by header name, including v2.18 and older.
     * Do not invent readings or change the original recording. */
    fun project(source: Reader, destination: Writer, format: TelemetryFormat) {
        val input = source.buffered()
        val output = destination.buffered()
        val headers = requireNotNull(input.readLine()) { "Empty Trip Recording" }
            .removePrefix("\uFEFF").split('\t')
        require("android_utc" in headers && headers.size == headers.distinct().size) { "Invalid Trip Header" }
        val indices = headers.withIndex().associate { it.value to it.index }
        val desired = columnsFor(format)
        val positions = desired.map { name -> indices[name] ?: legacyNames[name]?.let { indices[it] } }
        output.write(desired.joinToString("\t") + "\n")
        input.forEachLine { row ->
            if (row.isNotEmpty()) {
                val cells = row.split('\t')
                output.write(positions.joinToString("\t") { index ->
                    index?.let { cells.getOrNull(it) }.orEmpty()
                } + "\n")
            }
        }
        output.flush()
    }
}
