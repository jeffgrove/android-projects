package com.jeffgrove.jeepdashboard

/** Calculations use US gallons, miles, seconds, and signed indicated torque.
 * The standard OBD actual percent torque PID is not measured wheel/brake torque. */
fun estimatedFuelRemaining(capacityGal: Double?, levelPct: Double?): Double? =
    if (capacityGal != null && capacityGal.isFinite() && capacityGal > 0.0 &&
        levelPct != null && levelPct.isFinite() && levelPct in 0.0..100.0)
        capacityGal * levelPct / 100.0 else null

fun instantFuelEconomy(speedMph: Double?, rateGalPerHr: Double?): Double? =
    if (speedMph != null && speedMph.isFinite() && speedMph >= 0.0 &&
        rateGalPerHr != null && rateGalPerHr.isFinite() && rateGalPerHr > 0.0)
        (speedMph / rateGalPerHr).takeIf { it.isFinite() } else null

fun calculatedEngineTorque(actualPct: Double?, referenceLbFt: Double?): Double? =
    if (actualPct != null && actualPct.isFinite() && referenceLbFt != null &&
        referenceLbFt.isFinite() && referenceLbFt > 0.0)
        (actualPct * referenceLbFt / 100.0).takeIf { it.isFinite() } else null

fun calculatedHorsepower(torqueLbFt: Double?, rpm: Double?): Double? =
    if (torqueLbFt != null && torqueLbFt.isFinite() && rpm != null && rpm.isFinite() && rpm >= 0.0)
        (torqueLbFt * rpm / 5252.113).takeIf { it.isFinite() } else null

data class FuelTripSnapshot(
    val usedGal: Double? = null,
    val idleGal: Double? = null,
    val matchedDistanceMi: Double = 0.0,
    val matchedFuelGal: Double = 0.0,
    val hasGaps: Boolean = false
) {
    val avgMpg: Double? get() = if (matchedFuelGal > 0.0)
        (matchedDistanceMi / matchedFuelGal).takeIf { it.isFinite() } else null
}

/** Integrate consecutive fresh PCM readings, never extrapolate across a missing
 * reading/disconnect or long pause. Match distance and fuel over the same
 * intervals so disconnected GPS mileage cannot inflate average MPG. */
class FuelTripMetrics {
    private data class Sample(val timeMs: Long, val rate: Double?, val state: MotionState,
                              val distanceMi: Double?, val speedKnown: Boolean)
    private var previous: Sample? = null
    private var used = 0.0
    private var idle = 0.0
    private var matchedDistance = 0.0
    private var matchedFuel = 0.0
    private var knownIntervals = 0
    private var gaps = false

    fun reset() {
        previous = null
        used = 0.0
        idle = 0.0
        matchedDistance = 0.0
        matchedFuel = 0.0
        knownIntervals = 0
        gaps = false
    }

    fun accept(timeMs: Long, rateGalPerHr: Double?, state: MotionState,
               distanceMi: Double?, speedKnown: Boolean) {
        val rate = rateGalPerHr?.takeIf { it.isFinite() && it >= 0.0 }
        val next = Sample(timeMs, rate, state, distanceMi, speedKnown)
        val old = previous
        previous = next
        if (old == null) return
        val dt = timeMs - old.timeMs
        if (dt <= 0L) return
        if (dt > 2500L || old.rate == null || rate == null) {
            gaps = true
            return
        }
        val gallons = (old.rate + rate) * 0.5 * dt / 3600000.0
        used += gallons
        knownIntervals++
        if (old.state.idle) idle += gallons
        // A valid first trip distance of zero is available after recording starts.
        if (old.speedKnown && speedKnown && old.distanceMi != null && distanceMi != null &&
            distanceMi >= old.distanceMi) {
            matchedFuel += gallons
            matchedDistance += distanceMi - old.distanceMi
        } else {
            gaps = true
        }
    }

    fun snapshot() = FuelTripSnapshot(
        usedGal = used.takeIf { knownIntervals > 0 },
        idleGal = idle.takeIf { knownIntervals > 0 },
        matchedDistanceMi = matchedDistance,
        matchedFuelGal = matchedFuel,
        hasGaps = gaps
    )
}
