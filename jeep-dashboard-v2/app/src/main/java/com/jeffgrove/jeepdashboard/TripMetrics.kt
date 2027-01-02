package com.jeffgrove.jeepdashboard

import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/** Below this provisional speed, a nonzero RPM can be cranking or shutting down,
 * not a verified running engine. Zero RPM is handled separately for ESS. */
fun isEngineRunningRpm(rpm: Double?): Boolean = rpm != null && rpm.isFinite() && rpm >= 400.0

enum class MotionState(val label: String) {
    MOVING("Moving Time"),
    IDLE_PARK("Idle In Park"),
    IDLE_NEUTRAL("Idle In Neutral"),
    IDLE_FORWARD("Idle In Forward Gear"),
    IDLE_REVERSE("Idle In Reverse"),
    IDLE_UNKNOWN_GEAR("Idle In Unknown Gear"),
    ESS("ESS Stop Time"),
    ENGINE_OFF("Engine-Off Stop Time"),
    STOP_UNKNOWN_ENGINE("Unknown Engine State"),
    UNKNOWN("Unknown Motion Time");

    val idle: Boolean get() = this in setOf(IDLE_PARK, IDLE_NEUTRAL, IDLE_FORWARD, IDLE_REVERSE, IDLE_UNKNOWN_GEAR)
    val stopped: Boolean get() = this != MOVING && this != UNKNOWN
}

/** Actual transmission gear while moving, not the selected PRND position. */
enum class MovingGear(val label: String) {
    FIRST("1"), SECOND("2"), THIRD("3"), FOURTH("4"),
    FIFTH("5"), SIXTH("6"), SEVENTH("7"), EIGHTH("8"),
    REVERSE("R"), NEUTRAL("N"), UNKNOWN("Unknown");

    companion object {
        fun fromCode(code: Int?): MovingGear = when (code) {
            1, 2, 3, 4, 5, 6, 7, 8 -> values()[requireNotNull(code) - 1]
            11 -> REVERSE
            0 -> NEUTRAL
            else -> UNKNOWN
        }
    }
}

data class TripSample(
    val elapsedMs: Long,
    val speedMps: Double?,
    val rpm: Double?,
    val gear: Int?,
    val connected: Boolean,
    val altitudeM: Double? = null,
    val altitudeAccuracyM: Double? = null,
    val fixElapsedMs: Long? = null,
    // Jeep ABS low-speed estimate; never tablet attitude.
    val pitchDeg: Double? = null,
    val rollDeg: Double? = null,
    val outsideTempF: Double? = null,
    val transmissionTempF: Double? = null
) {
    fun state(): MotionState = when {
        speedMps == null || !speedMps.isFinite() || speedMps < 0 -> MotionState.UNKNOWN
        speedMps > 0 -> MotionState.MOVING
        !connected || rpm == null || !rpm.isFinite() || rpm < 0 -> MotionState.STOP_UNKNOWN_ENGINE
        rpm == 0.0 -> if (gear == 0) MotionState.ESS else if (gear == null) MotionState.STOP_UNKNOWN_ENGINE else MotionState.ENGINE_OFF
        !isEngineRunningRpm(rpm) -> MotionState.STOP_UNKNOWN_ENGINE
        else -> when (gear ?: -1) {
            13 -> MotionState.IDLE_PARK
            0 -> MotionState.IDLE_NEUTRAL
            in 1..8 -> MotionState.IDLE_FORWARD
            11 -> MotionState.IDLE_REVERSE
            else -> MotionState.IDLE_UNKNOWN_GEAR
        }
    }
}

data class TripSnapshot(
    val started: Boolean = false,
    val running: Boolean = false,
    val interrupted: Boolean = false,
    val elapsedMs: Long = 0,
    val distanceM: Double? = null,
    val ascentM: Double? = null,
    val descentM: Double? = null,
    val minAltitudeM: Double? = null,
    val maxAltitudeM: Double? = null,
    val durations: Map<MotionState, Long> = emptyMap(),
    val disconnectMs: Long = 0,
    val startUtcMs: Long = 0,
    val endUtcMs: Long? = null,
    val minPitchDeg: Double? = null,
    val maxPitchDeg: Double? = null,
    val minRollDeg: Double? = null,
    val maxRollDeg: Double? = null,
    val movingGearMs: Map<MovingGear, Long> = emptyMap(),
    val minOutsideTempF: Double? = null,
    val maxOutsideTempF: Double? = null,
    val avgOutsideTempF: Double? = null,
    val maxSpeedMps: Double? = null,
    val avgAltitudeDistanceM: Double? = null,
    val avgAltitudeTimeM: Double? = null,
    val minTransmissionTempF: Double? = null,
    val maxTransmissionTempF: Double? = null,
    val avgTransmissionTempF: Double? = null,
    val engineRunningMs: Long? = null
) {
    fun duration(state: MotionState): Long = durations[state] ?: 0
    val elapsedSeconds get() = elapsedMs / 1000
    val movingMs get() = duration(MotionState.MOVING)
    val stopMs get() = MotionState.values().filter { it.stopped }.sumOf { duration(it) }
    val idleMs get() = MotionState.values().filter { it.idle }.sumOf { duration(it) }
    // In the summary, unknown motion is grouped with stops. Raw state durations
    // and the existing known-stop calculation remain available.
    val stopUnknownMs get() = duration(MotionState.ENGINE_OFF) +
        duration(MotionState.STOP_UNKNOWN_ENGINE) + duration(MotionState.UNKNOWN)
    val totalStopMs get() = stopMs + duration(MotionState.UNKNOWN)

    // On screen, distribute whole seconds without losing fractional seconds
    // from each individual gear. Historical checkpoints without gear data
    // attribute their moving time to Unknown.
    fun displayedGearMs(): Map<MovingGear, Long> {
        val gears = MovingGear.values()
        val raw = gears.associateWith { (movingGearMs[it] ?: 0L).coerceAtLeast(0L) }.toMutableMap()
        val known = raw.values.sum()
        raw[MovingGear.UNKNOWN] = raw.getValue(MovingGear.UNKNOWN) + (movingMs - known).coerceAtLeast(0L)
        val seconds = raw.mapValues { it.value / 1000L }.toMutableMap()
        val extra = (movingMs / 1000L - seconds.values.sum()).coerceIn(0L, gears.size.toLong()).toInt()
        gears.sortedByDescending { raw.getValue(it) % 1000L }.take(extra).forEach {
            seconds[it] = seconds.getValue(it) + 1L
        }
        return seconds.mapValues { it.value * 1000L }
    }

    val maxSpeedMph: Double? get() = maxSpeedMps?.times(2.236936292)
    val avgMovingMph: Double? get() = distanceM?.takeIf { movingMs > 0 }?.let { it / (movingMs / 1000.0) * 2.236936292 }
}

/** GNSS ground speed, never position differences. Two consecutive distinct
 * quality fixes must agree before asserting moving or stopped. A less precise
 * speed estimate may still support movement when it is well above its error;
 * repeated near-zero estimates receive a more conservative three-fix check.
 * Missing accuracy, stale fixes and ambiguous speeds still remain unknown. */
class GpsMotionFilter {
    private var lastFix = Long.MIN_VALUE
    private var candidate: Boolean? = null
    private var count = 0
    private var accepted: Double? = null
    private var moving = false

    fun reset() {
        lastFix = Long.MIN_VALUE
        candidate = null
        count = 0
        accepted = null
        moving = false
    }

    fun accept(fixMs: Long, nowMs: Long, speed: Double?, horizontal: Double?, accuracy: Double?): Double? {
        if (nowMs - fixMs !in 0L..2500L || speed == null || !speed.isFinite() || speed !in 0.0..100.0 ||
            horizontal == null || !horizontal.isFinite() || horizontal !in 0.0..20.0 ||
            accuracy == null || !accuracy.isFinite() || accuracy !in 0.0..2.0) {
            reset()
            return null
        }
        if (fixMs == lastFix) return accepted
        if (lastFix != Long.MIN_VALUE && (fixMs <= lastFix || fixMs - lastFix > 2500)) reset()
        lastFix = fixMs
        val next = when {
            speed <= 0.45 -> false
            speed >= max(if (moving) 0.6 else 0.9, 2.0 * accuracy) -> true
            else -> null
        }
        if (next == null) {
            candidate = null
            count = 0
            accepted = null
            return null
        }
        count = if (candidate == next) count + 1 else 1
        candidate = next
        val required = if (!next && accuracy > 0.8) 3 else 2
        if (count >= required) {
            moving = next
            accepted = if (next) speed else 0.0
        } else accepted = null
        return accepted
    }
}

/** Fifteen distinct, recent, quality GPS heights. This history is collected
 * even when no trip is recording, and is never counted as trip gain or loss. */
data class ElevationBaseline(val altitudeM: Double, val lastFixMs: Long)

class RollingElevationBaseline {
    companion object {
        const val SAMPLE_COUNT = 15
        private const val WINDOW_MS = 30_000L

        fun valid(fixMs: Long?, nowMs: Long, altitudeM: Double?, accuracyM: Double?): Boolean =
            fixMs != null && altitudeM != null && altitudeM.isFinite() &&
                accuracyM != null && accuracyM.isFinite() && accuracyM in 0.0..15.0 &&
                nowMs - fixMs in 0L..3500L
    }

    private data class Height(val fixMs: Long, val altitudeM: Double)
    private val samples = ArrayDeque<Height>()

    fun clear() = samples.clear()

    fun observe(fixMs: Long?, nowMs: Long, altitudeM: Double?, accuracyM: Double?) {
        if (!valid(fixMs, nowMs, altitudeM, accuracyM)) return
        val timestamp = requireNotNull(fixMs)
        val previous = samples.peekLast()
        if (previous != null && timestamp <= previous.fixMs) return
        while (samples.isNotEmpty() && timestamp - samples.first().fixMs > WINDOW_MS)
            samples.removeFirst()
        samples.addLast(Height(timestamp, requireNotNull(altitudeM)))
        while (samples.size > SAMPLE_COUNT) samples.removeFirst()
    }

    fun baseline(nowMs: Long, notBeforeMs: Long = Long.MIN_VALUE): ElevationBaseline? {
        val latest = samples.peekLast() ?: return null
        if (nowMs - latest.fixMs !in 0L..3500L) return null
        val recent = samples.filter { it.fixMs >= notBeforeMs && nowMs - it.fixMs in 0L..WINDOW_MS }
        if (recent.size != SAMPLE_COUNT) return null
        return ElevationBaseline(recent.map { it.altitudeM }.average(), latest.fixMs)
    }
}

/** Monotonic time accounting. Missing/stale intervals are unknown, not stops.
 * Disconnect overlaps motion states; it is never subtracted from moving time. */
class TripMetrics {
    // The rolling GPS history survives trip resets, but never a GPS-session
    // reset. The trip's elevation statistics themselves are cleared on Start.
    private val elevationHistory = RollingElevationBaseline()
    private var startMs: Long? = null
    private var startUtc = 0L
    private var endUtc: Long? = null
    private var last: TripSample? = null
    private var accountedUntil = 0L
    private val durations = mutableMapOf<MotionState, Long>()
    private var disconnect = 0L
    private val movingGearMs = mutableMapOf<MovingGear, Long>()
    private var minOutsideTemp: Double? = null
    private var maxOutsideTemp: Double? = null
    private var outsideTempIntegral = 0.0
    private var outsideTempDuration = 0L
    private var maxSpeed: Double? = null
    private var altitudeTimeIntegral = 0.0
    private var altitudeTimeDuration = 0L
    private var altitudeDistanceIntegral = 0.0
    private var altitudeDistance = 0.0
    private var minTransmission: Double? = null
    private var maxTransmission: Double? = null
    private var transmissionIntegral = 0.0
    private var transmissionDuration = 0L
    private var engineRunning = 0L
    private var engineKnown = 0L
    private var distance: Double? = null
    private var ascent: Double? = null
    private var descent: Double? = null
    private var minimum: Double? = null
    private var maximum: Double? = null
    private var minPitch: Double? = null
    private var maxPitch: Double? = null
    private var minRoll: Double? = null
    private var maxRoll: Double? = null
    private var filtered: Double? = null
    private var anchor: Double? = null
    private var lastFix: Long? = null
    private var ended = false

    fun start(nowMs: Long, utcMs: Long) {
        reset()
        startMs = nowMs
        startUtc = utcMs
        accountedUntil = nowMs
        elevationHistory.baseline(nowMs)?.let(::initializeElevation)
    }

    fun reset() {
        startMs = null
        startUtc = 0L
        endUtc = null
        last = null
        accountedUntil = 0L
        durations.clear()
        disconnect = 0L
        movingGearMs.clear()
        minOutsideTemp = null
        maxOutsideTemp = null
        outsideTempIntegral = 0.0
        outsideTempDuration = 0L
        maxSpeed = null
        altitudeTimeIntegral = 0.0
        altitudeTimeDuration = 0L
        altitudeDistanceIntegral = 0.0
        altitudeDistance = 0.0
        minTransmission = null
        maxTransmission = null
        transmissionIntegral = 0.0
        transmissionDuration = 0L
        engineRunning = 0L
        engineKnown = 0L
        distance = null
        ascent = null
        descent = null
        minimum = null
        maximum = null
        minPitch = null
        maxPitch = null
        minRoll = null
        maxRoll = null
        filtered = null
        anchor = null
        lastFix = null
        ended = false
    }

    private fun add(state: MotionState, milliseconds: Long) {
        durations[state] = (durations[state] ?: 0L) + milliseconds
    }

    fun accept(sample: TripSample) {
        val started = startMs ?: return
        if (ended || sample.elapsedMs < started || sample.elapsedMs < accountedUntil ||
            (last != null && sample.elapsedMs <= last!!.elapsedMs)) return
        val previous = last
        val dt = sample.elapsedMs - accountedUntil
        if (dt > 0) {
            if (previous == null || dt > 2500) {
                add(MotionState.UNKNOWN, dt)
                if (previous != null) {
                    anchor = null
                    filtered = null
                }
            } else {
                val oldState = previous.state()
                val newState = sample.state()
                val state = if (newState == MotionState.UNKNOWN) MotionState.UNKNOWN
                    else if (oldState.stopped && newState.stopped && oldState != newState)
                        MotionState.STOP_UNKNOWN_ENGINE
                    else oldState
                add(state, dt)
                if (!previous.connected) disconnect += dt
                // Weight outside temperature by time, not by number of polls.
                // Never integrate across a missing sample, disconnected period or long gap.
                val oldTemp = validOutsideTemp(previous)
                if (oldTemp != null && validOutsideTemp(sample) != null) {
                    outsideTempIntegral += oldTemp * dt
                    outsideTempDuration += dt
                }
                // Both altitude samples must be fresh, quality GPS measurements.
                // Use the same interval distance as the existing trip odometer.
                val meanAltitude = validAverageAltitude(previous)?.let { old ->
                    validAverageAltitude(sample)?.let { new -> (old + new) / 2.0 }
                }
                if (meanAltitude != null) {
                    altitudeTimeIntegral += meanAltitude * dt
                    altitudeTimeDuration += dt
                }
                val oldTransmission = validTransmissionTemp(previous)
                if (oldTransmission != null && validTransmissionTemp(sample) != null) {
                    transmissionIntegral += oldTransmission * dt.toDouble()
                    transmissionDuration += dt
                }
                // Count only intervals with known engine state at both ends.
                // Independent of vehicle speed; ESS and key-off contribute zero.
                val oldRunning = engineState(previous)
                val newRunning = engineState(sample)
                if (oldRunning != null && oldRunning == newRunning) {
                    engineKnown += dt
                    if (oldRunning) engineRunning += dt
                }
                if (state == MotionState.MOVING) {
                    val gear = MovingGear.fromCode(previous.gear.takeIf { previous.connected })
                    movingGearMs[gear] = (movingGearMs[gear] ?: 0L) + dt
                    val oldSpeed = previous.speedMps ?: 0.0
                    val speed = if (newState == MotionState.MOVING) (oldSpeed + requireNotNull(sample.speedMps)) / 2 else oldSpeed
                    val segmentM = speed * dt / 1000.0
                    distance = (distance ?: 0.0) + segmentM
                    if (meanAltitude != null && segmentM > 0.0) {
                        altitudeDistanceIntegral += meanAltitude * segmentM
                        altitudeDistance += segmentM
                    }
                }
            }
        }
        if (sample.state() != MotionState.UNKNOWN && distance == null) distance = 0.0
        observeSpeed(sample.speedMps)
        acceptAltitude(sample)
        validTransmissionTemp(sample)?.let { temp ->
            minTransmission = minTransmission?.let { minOf(it, temp) } ?: temp
            maxTransmission = maxTransmission?.let { maxOf(it, temp) } ?: temp
        }
        validOutsideTemp(sample)?.let { temp ->
            minOutsideTemp = minOutsideTemp?.let { minOf(it, temp) } ?: temp
            maxOutsideTemp = maxOutsideTemp?.let { maxOf(it, temp) } ?: temp
        }
        sample.pitchDeg?.takeIf { it.isFinite() }?.let { angle ->
            minPitch = minPitch?.let { minOf(it, angle) } ?: angle
            maxPitch = maxPitch?.let { maxOf(it, angle) } ?: angle
        }
        sample.rollDeg?.takeIf { it.isFinite() }?.let { angle ->
            minRoll = minRoll?.let { minOf(it, angle) } ?: angle
            maxRoll = maxRoll?.let { maxOf(it, angle) } ?: angle
        }
        last = sample
        accountedUntil = sample.elapsedMs
    }

    /** Also called for each valid live speed reading between trip ticks. */
    fun observeSpeed(speedMps: Double?) {
        if (startMs == null || ended) return
        speedMps?.takeIf { it.isFinite() && it >= 0.0 }?.let { speed ->
            maxSpeed = maxSpeed?.let { maxOf(it, speed) } ?: speed
        }
    }

    private fun validAverageAltitude(sample: TripSample): Double? =
        sample.altitudeM?.takeIf {
            RollingElevationBaseline.valid(sample.fixElapsedMs, sample.elapsedMs, it, sample.altitudeAccuracyM)
        }

    private fun validTransmissionTemp(sample: TripSample): Double? =
        sample.transmissionTempF?.takeIf { sample.connected && it.isFinite() }

    private fun engineState(sample: TripSample): Boolean? {
        val rpm = sample.rpm?.takeIf { sample.connected && it.isFinite() } ?: return null
        return when {
            isEngineRunningRpm(rpm) -> true
            rpm == 0.0 -> false
            else -> null
        }
    }

    private fun validOutsideTemp(sample: TripSample): Double? =
        sample.outsideTempF?.takeIf { sample.connected && it.isFinite() }

    /** Called for every actual GPS fix, including before recording starts.
     * The trip ticker also calls this as a fallback; repeated timestamps do
     * not add samples or initialize a second time. */
    fun observeElevationFix(fixMs: Long?, nowMs: Long, altitudeM: Double?, accuracyM: Double?) {
        elevationHistory.observe(fixMs, nowMs, altitudeM, accuracyM)
        val started = startMs ?: return
        if (!ended && minimum == null) {
            // With fewer than fifteen pre-trip samples, use the first fifteen
            // valid fixes at or after starting the trip, not a partial average.
            elevationHistory.baseline(nowMs, started)?.let(::initializeElevation)
        }
    }

    fun clearElevationHistory() {
        elevationHistory.clear()
        anchor = null
        filtered = null
        lastFix = null
    }

    private fun initializeElevation(baseline: ElevationBaseline) {
        minimum = baseline.altitudeM
        maximum = baseline.altitudeM
        ascent = 0.0
        descent = 0.0
        anchor = baseline.altitudeM
        filtered = baseline.altitudeM
        lastFix = baseline.lastFixMs
    }

    private fun acceptAltitude(sample: TripSample) {
        val fix = sample.fixElapsedMs
        val altitude = sample.altitudeM
        val accuracy = sample.altitudeAccuracyM
        if (!RollingElevationBaseline.valid(fix, sample.elapsedMs, altitude, accuracy)) {
            anchor = null
            filtered = null
            lastFix = null
            return
        }
        val fixMs = requireNotNull(fix)
        val height = requireNotNull(altitude)
        val verticalAccuracy = requireNotNull(accuracy)
        observeElevationFix(fixMs, sample.elapsedMs, height, verticalAccuracy)
        // Suppress gain, loss and extrema until the full average is ready.
        if (minimum == null || lastFix?.let { fixMs <= it } == true) return
        val dt = lastFix?.let { (fixMs - it) / 1000.0 }
        if (dt == null || dt !in 0.0..5.0) {
            anchor = null
            filtered = null
        }
        val smooth = filtered?.let { it + (1 - exp(-(dt ?: 1.0) / 3.0)) * (height - it) } ?: height
        filtered = smooth
        lastFix = fixMs
        minimum = minimum?.let { minOf(it, smooth) } ?: smooth
        maximum = maximum?.let { maxOf(it, smooth) } ?: smooth
        if (ascent == null) ascent = 0.0
        if (descent == null) descent = 0.0
        val base = anchor
        if (base == null || sample.state() != MotionState.MOVING) {
            anchor = smooth
        } else {
            val delta = smooth - base
            if (abs(delta) >= max(3.0, verticalAccuracy)) {
                if (delta > 0) ascent = requireNotNull(ascent) + delta
                else descent = requireNotNull(descent) - delta
                anchor = smooth
            }
        }
    }

    fun end(nowMs: Long, utcMs: Long) {
        if (startMs == null || ended) return
        add(MotionState.UNKNOWN, (nowMs - accountedUntil).coerceAtLeast(0))
        accountedUntil = max(nowMs, accountedUntil)
        ended = true
        endUtc = utcMs
    }

    fun snapshot(nowMs: Long): TripSnapshot {
        val start = startMs ?: return TripSnapshot()
        val end = if (ended) accountedUntil else max(nowMs, accountedUntil)
        val copy = durations.toMutableMap()
        val unaccounted = end - accountedUntil
        if (unaccounted > 0) copy[MotionState.UNKNOWN] = (copy[MotionState.UNKNOWN] ?: 0) + unaccounted
        return TripSnapshot(true, !ended, false, end - start, distance, ascent, descent, minimum, maximum,
            copy, disconnect, startUtc, endUtc, minPitch, maxPitch, minRoll, maxRoll,
            movingGearMs.toMap(), minOutsideTemp, maxOutsideTemp,
            if (outsideTempDuration > 0L) outsideTempIntegral / outsideTempDuration else null,
            maxSpeed,
            if (altitudeDistance > 0.0) altitudeDistanceIntegral / altitudeDistance else null,
            if (altitudeTimeDuration > 0L) altitudeTimeIntegral / altitudeTimeDuration else null,
            minTransmission, maxTransmission,
            if (transmissionDuration > 0L) transmissionIntegral / transmissionDuration else null,
            engineRunning.takeIf { engineKnown > 0L })
    }
}
