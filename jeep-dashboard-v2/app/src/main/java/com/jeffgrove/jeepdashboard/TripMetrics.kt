package com.jeffgrove.jeepdashboard

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

data class TripSample(
    val elapsedNanos: Long,
    val speedMps: Double?,
    val horizontalAccuracyM: Double?,
    val altitudeM: Double?,
    val verticalAccuracyM: Double?
)

data class TripSnapshot(
    val started: Boolean = false,
    val running: Boolean = false,
    val elapsedSeconds: Long = 0,
    val distanceM: Double? = null,
    val ascentM: Double? = null,
    val descentM: Double? = null
)

/** Foreground GPS trip estimates. Never integrate across a missing or stale fix. */
class TripMetrics {
    private var startedAt: Long? = null
    private var endedAt: Long? = null
    private var previous: TripSample? = null
    private var distance = 0.0
    private var ascent = 0.0
    private var descent = 0.0
    private var distanceObserved = false
    private var altitudeObserved = false
    private var altitudeFiltered: Double? = null
    private var altitudeAnchor: Double? = null

    fun start(now: Long) {
        startedAt = now
        endedAt = null
        distance = 0.0
        ascent = 0.0
        descent = 0.0
        distanceObserved = false
        altitudeObserved = false
        breakSegment()
    }

    fun end(now: Long) {
        if (startedAt != null && endedAt == null) endedAt = now
        breakSegment()
    }

    fun reset() {
        startedAt = null
        endedAt = null
        distance = 0.0
        ascent = 0.0
        descent = 0.0
        distanceObserved = false
        altitudeObserved = false
        breakSegment()
    }

    fun breakSegment() {
        previous = null
        altitudeFiltered = null
        altitudeAnchor = null
    }

    private fun speed(sample: TripSample): Double? {
        val accuracy = sample.horizontalAccuracyM ?: return null
        if (!accuracy.isFinite() || accuracy !in 0.0..20.0) return null
        val speed = sample.speedMps ?: return null
        if (!speed.isFinite() || speed !in 0.0..100.0) return null
        return if (speed < 0.5) 0.0 else speed
    }

    fun accept(sample: TripSample) {
        val start = startedAt ?: return
        if (endedAt != null || sample.elapsedNanos < start) return
        val old = previous
        if (old != null && sample.elapsedNanos <= old.elapsedNanos) return
        val currentSpeed = speed(sample)
        val dt = old?.let { (sample.elapsedNanos - it.elapsedNanos) / 1e9 }
        if (currentSpeed == null) {
            breakSegment()
            return
        }
        if (dt == null || dt > 5.0) breakSegment()
        val oldSpeed = previous?.let(::speed)
        if (oldSpeed != null && dt != null && dt in 0.0..5.0) {
            distance += (oldSpeed + currentSpeed) * 0.5 * dt
        }
        distanceObserved = true

        val altitude = sample.altitudeM
        val accuracy = sample.verticalAccuracyM
        if (altitude == null || !altitude.isFinite() || accuracy == null ||
            !accuracy.isFinite() || accuracy !in 0.0..15.0) {
            altitudeFiltered = null
            altitudeAnchor = null
        } else {
            altitudeObserved = true
            val filtered = altitudeFiltered?.let { oldAltitude ->
                val alpha = 1.0 - exp(-(dt ?: 1.0).coerceIn(0.0, 5.0) / 3.0)
                oldAltitude + alpha * (altitude - oldAltitude)
            } ?: altitude
            altitudeFiltered = filtered
            val anchor = altitudeAnchor
            if (anchor == null || (currentSpeed == 0.0 && (oldSpeed ?: 0.0) == 0.0)) {
                // Rebase when stationary rather than counting wandering GPS altitude.
                altitudeAnchor = filtered
            } else {
                val delta = filtered - anchor
                if (abs(delta) >= max(3.0, accuracy)) {
                    if (delta > 0) ascent += delta else descent -= delta
                    altitudeAnchor = filtered
                }
            }
        }
        previous = sample
    }

    fun snapshot(now: Long): TripSnapshot {
        val start = startedAt ?: return TripSnapshot()
        return TripSnapshot(
            started = true,
            running = endedAt == null,
            elapsedSeconds = ((endedAt ?: now) - start).coerceAtLeast(0L) / 1_000_000_000L,
            distanceM = distance.takeIf { distanceObserved },
            ascentM = ascent.takeIf { altitudeObserved },
            descentM = descent.takeIf { altitudeObserved }
        )
    }
}
