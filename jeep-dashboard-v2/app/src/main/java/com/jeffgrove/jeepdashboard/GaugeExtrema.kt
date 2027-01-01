package com.jeffgrove.jeepdashboard

// Keep this list in the same order as the Gauge Details table.
val gaugeDetailFields = listOf(
    LiveField.COOLANT, LiveField.TRANSMISSION, LiveField.OIL, LiveField.VOLTAGE,
    LiveField.RPM, LiveField.LOAD, LiveField.THROTTLE, LiveField.RELATIVE_THROTTLE,
    LiveField.ACTUAL_TORQUE, LiveField.IGNITION_TIMING,
    LiveField.OUTSIDE, LiveField.INTAKE, LiveField.BAROMETRIC_PRESSURE, LiveField.MANIFOLD_PRESSURE
)

data class GaugeExtrema(val minimum: Double, val maximum: Double)

/**
 * Start each gauge independently at its first normal operating reading.
 * Temperature warm-up exclusions are independent of the display color bands.
 * Thereafter include all valid excursions, including warnings. For oil and
 * voltage, and fields without a normal band, only include engine-running data.
 * Gear is categorical, not a numeric gauge.
 */
fun accumulateGaugeExtrema(
    field: LiveField, previous: GaugeExtrema?, value: Double?, rpm: Double?
): GaugeExtrema? {
    if (field !in gaugeDetailFields || field == LiveField.GEAR || value == null || !value.isFinite())
        return previous
    val engineRunning = if (field == LiveField.OIL || field == LiveField.ACTUAL_TORQUE) isEngineRunningRpm(rpm)
        else rpm != null && rpm.isFinite() && rpm > 0.0
    val spec = GaugeSpec.values().firstOrNull { it.field == field }
    if ((!engineRunning) && (spec == null || field == LiveField.OIL || field == LiveField.VOLTAGE))
        return previous
    if (previous == null) {
        if (field == LiveField.COOLANT && value < 190.0) return null
        if (field == LiveField.TRANSMISSION && value < 160.0) return null
        if (spec != null && spec.zone(value, rpm) != GaugeZone.NORMAL) return null
        return GaugeExtrema(value, value)
    }
    return extendGaugeExtrema(previous, value)
}

enum class CalculatedPerformance(val label: String, val unit: String) {
    TORQUE("Calculated Engine Torque", "lb-ft"), HORSEPOWER("Calculated Horsepower", "hp")
}

fun extendGaugeExtrema(previous: GaugeExtrema?, value: Double?): GaugeExtrema? {
    if (value == null || !value.isFinite()) return previous
    return previous?.let { GaugeExtrema(minOf(it.minimum, value), maxOf(it.maximum, value)) }
        ?: GaugeExtrema(value, value)
}
