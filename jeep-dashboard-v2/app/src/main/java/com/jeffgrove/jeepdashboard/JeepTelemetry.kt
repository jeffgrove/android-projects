package com.jeffgrove.jeepdashboard

import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.round

/** Read-only UDS identifiers observed on the 2023 JL Rubicon XR.
 * Request and response CAN identifiers are deliberately explicit: the IPC and
 * ABS response identifiers do not follow the usual request + 8 rule.
 */
enum class JeepDid(val requestId: Int, val responseId: Int, val identifier: Int, val dataLength: Int) {
    OUTSIDE(0x742, 0x4C2, 0x0200, 5),
    TRANSFER_STATUS(0x7E1, 0x7E9, 0x503D, 1),
    LOW_RANGE_RATIO(0x7E1, 0x7E9, 0x5552, 2),
    ABS_ANALOG(0x747, 0x4C7, 0x2002, 31),
    ABS_OFFSETS(0x747, 0x4C7, 0x2007, 21);

    val request: String get() = String.format(Locale.US, "22%04X", identifier)
}

data class DidBlockReply(val data: List<Int>? = null, val negativeCode: Int? = null) {
    val explicitlyRejected: Boolean
        get() = TransmissionReply(negativeCode = negativeCode).explicitlyRejected
}

fun transferCaseLabel(code: Int): String = when (code) {
    0 -> "Shifting"
    1 -> "4WD Low"
    3 -> "2WD"
    4 -> "Neutral"
    5 -> "4WD Auto"
    6 -> "4WD Part Time"
    else -> "Unknown (%02X)".format(Locale.US, code)
}

fun signed16(data: List<Int>, offset: Int): Int =
    ((data[offset] shl 8) or data[offset + 1]).toShort().toInt()

fun dataHex(data: List<Int>): String = data.joinToString(" ") { String.format(Locale.US, "%02X", it) }

/** Provisional scales correlated with the 2027-01-01 JScan capture. */
object JeepCalibration {
    const val ACCEL_SCALE = 0.0272
    const val YAW_SCALE = 0.098
    const val YAW_OFFSET_SCALE = 0.125
    const val STEERING_WHEEL_SCALE = 0.1
    const val STEERING_RATIO = 15.0
    const val GRAVITY = 9.80665
    const val MAX_INCLINATION_SPEED_MPH = 3.0

    fun roundedSteering(angle: Double): Double = (round(angle * 5.0) / 5.0).let { if (it == 0.0) 0.0 else it }
    fun steeringDisplay(angle: Double?): String =
        angle?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.1f", roundedSteering(it)) } ?: "—"
}

/** Each analog field is followed by its own status byte. 01 was Valid in
 * JScan; other observed values are not assumed valid. Retain all raw bytes
 * even when a field is invalid so later analysis can refine this rule. */
data class AbsAnalog(val data: List<Int>) {
    init { require(data.size == JeepDid.ABS_ANALOG.dataLength) }
    val longitudinalRaw get() = signed16(data, 0)
    val lateralRaw get() = signed16(data, 3)
    val yawRaw get() = signed16(data, 6)
    val steeringRaw get() = signed16(data, 9)
    val longitudinalMps2 get() = (longitudinalRaw * JeepCalibration.ACCEL_SCALE).takeIf { data[2] == 1 }
    val lateralMps2 get() = (lateralRaw * JeepCalibration.ACCEL_SCALE).takeIf { data[5] == 1 }
    val yawDegPerSecond get() = (yawRaw * JeepCalibration.YAW_SCALE).takeIf { data[8] == 1 }
    val steeringWheelDeg get() = (steeringRaw * JeepCalibration.STEERING_WHEEL_SCALE).takeIf { data[11] == 1 }
    val frontWheelDeg get() = steeringWheelDeg?.div(JeepCalibration.STEERING_RATIO)
}

data class AbsOffsets(val data: List<Int>) {
    init { require(data.size == JeepDid.ABS_OFFSETS.dataLength) }
    val longitudinalRaw get() = signed16(data, 0)
    val lateralRaw get() = signed16(data, 3)
    val yawRaw get() = signed16(data, 6)
    val longitudinalMps2 get() = (longitudinalRaw * JeepCalibration.ACCEL_SCALE).takeIf { data[2] == 1 }
    val lateralMps2 get() = (lateralRaw * JeepCalibration.ACCEL_SCALE).takeIf { data[5] == 1 }
    val yawDegPerSecond get() = (yawRaw * JeepCalibration.YAW_OFFSET_SCALE).takeIf { data[8] == 1 }
}

data class AbsMotion(val analog: AbsAnalog, val inclination: Inclination?)
data class TimedJeepSample<T>(val value: T, val measuredAtMs: Long) {
    fun fresh(now: Long, maxAge: Long): T? = value.takeIf { isFreshSample(measuredAtMs, now, maxAge) }
}

/** A first-pass low-speed estimate, not a calibrated attitude measurement.
 * No offset subtraction (the ECU may already compensate), no extrapolation,
 * and no inference at normal road speeds. Reset between gaps and stops of
 * valid low-speed data. Positive signs are provisional pending Jeep comparison.
 */
class JeepInclinationEstimator {
    private var filteredLong: Double? = null
    private var filteredLat: Double? = null
    private var lastMs: Long? = null

    fun reset() {
        filteredLong = null
        filteredLat = null
        lastMs = null
    }

    fun accept(analog: AbsAnalog, speedMph: Double?, now: Long): Inclination? {
        val longitudinal = analog.longitudinalMps2
        val lateral = analog.lateralMps2
        if (speedMph == null || speedMph !in 0.0..JeepCalibration.MAX_INCLINATION_SPEED_MPH ||
            longitudinal == null || lateral == null) {
            reset()
            return null
        }
        val dt = lastMs?.let { now - it }
        val gain = if (dt == null || dt !in 1L..3500L) 1.0 else 1.0 - exp(-dt / 850.0)
        val x = filteredLong?.let { it + gain * (longitudinal - it) } ?: longitudinal
        val y = filteredLat?.let { it + gain * (lateral - it) } ?: lateral
        filteredLong = x
        filteredLat = y
        lastMs = now
        return angles(x, y)
    }

    companion object {
        fun angles(longitudinal: Double, lateral: Double): Inclination? {
            val pitchRatio = longitudinal / JeepCalibration.GRAVITY
            if (!pitchRatio.isFinite() || pitchRatio !in -1.0..1.0) return null
            val pitch = asin(pitchRatio)
            val transverseGravity = JeepCalibration.GRAVITY * cos(pitch)
            if (transverseGravity < 1e-6) return null
            val rollRatio = lateral / transverseGravity
            if (!rollRatio.isFinite() || rollRatio !in -1.0..1.0) return null
            return Inclination(Math.toDegrees(pitch), Math.toDegrees(asin(rollRatio)))
        }
    }
}
