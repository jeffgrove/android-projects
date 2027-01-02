package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test

class TripMetricsTest {
    private fun sample(
        seconds: Long, speed: Double? = 2.0, rpm: Double? = 800.0, gear: Int? = 1,
        connected: Boolean = true, altitude: Double? = 100.0, accuracy: Double? = 3.0
    ) = TripSample(seconds * 1000, speed, rpm, gear, connected, altitude, accuracy, seconds * 1000)

    @Test
    fun stateClassification() {
        assertEquals(MotionState.MOVING, sample(0, gear = 11).state())
        assertEquals(MotionState.IDLE_PARK, sample(0, 0.0, gear = 13).state())
        assertEquals(MotionState.IDLE_NEUTRAL, sample(0, 0.0, gear = 0).state())
        assertEquals(MotionState.IDLE_FORWARD, sample(0, 0.0, gear = 1).state())
        assertEquals(MotionState.IDLE_REVERSE, sample(0, 0.0, gear = 11).state())
        assertEquals(MotionState.IDLE_UNKNOWN_GEAR, sample(0, 0.0, gear = null).state())
        assertEquals(MotionState.ESS, sample(0, 0.0, 0.0, 0).state())
        assertEquals(MotionState.ENGINE_OFF, sample(0, 0.0, 0.0, 13).state())
        assertEquals(MotionState.STOP_UNKNOWN_ENGINE, sample(0, 0.0, 0.0, 0, false).state())
        assertEquals(MotionState.STOP_UNKNOWN_ENGINE, sample(0, 0.0, rpm = null).state())
        assertEquals(MotionState.UNKNOWN, sample(0, null).state())
        for (rpm in listOf(37.0, 238.0, 240.0, 399.0)) {
            assertEquals(MotionState.STOP_UNKNOWN_ENGINE, sample(0, 0.0, rpm, 13).state())
        }
        assertEquals(MotionState.IDLE_PARK, sample(0, 0.0, 650.0, 13).state())
        assertEquals(MotionState.STOP_UNKNOWN_ENGINE, sample(0, 0.0, 0.0, null).state())
    }

    @Test
    fun elapsedMovingStopUnknownAndDisconnectDoNotDoubleCount() {
        val trip = TripMetrics()
        trip.start(0, 100000)
        trip.accept(sample(0))
        trip.accept(sample(1, connected = false, gear = null, rpm = null))
        trip.accept(sample(2, connected = false, gear = null, rpm = null))
        trip.accept(sample(3, 0.0, connected = false, rpm = null))
        trip.accept(sample(4, 0.0, connected = false, rpm = null))
        trip.accept(sample(5, null, connected = false, rpm = null))
        trip.accept(sample(6, null, connected = false, rpm = null))
        trip.end(6000, 106000)
        val result = trip.snapshot(9000)
        assertFalse(result.running)
        assertEquals(6000L, result.elapsedMs)
        assertEquals(3000L, result.movingMs)
        assertEquals(1000L, result.stopMs)
        assertEquals(2000L, result.duration(MotionState.UNKNOWN))
        assertEquals(5000L, result.disconnectMs)
        assertEquals(6.0, result.distanceM!!, 1e-9)
        assertEquals(4.473872584, result.avgMovingMph!!, 1e-9)
        assertEquals(result.elapsedMs, result.durations.values.sum())
    }

    @Test
    fun longGapNeverIntegratesMissingDistance() {
        val trip = TripMetrics()
        trip.start(0, 0)
        trip.accept(sample(0))
        trip.accept(sample(1))
        trip.accept(sample(10))
        trip.accept(sample(11))
        trip.accept(sample(11)) // duplicate
        trip.accept(sample(9)) // out of order
        val result = trip.snapshot(11000)
        assertEquals(4.0, result.distanceM!!, 1e-9)
        assertEquals(9000L, result.duration(MotionState.UNKNOWN))
        assertEquals(2000L, result.movingMs)
    }

    @Test
    fun continuousIdleAndEssStaySeparate() {
        val trip = TripMetrics()
        trip.start(0, 0)
        for (t in 0L..3L) trip.accept(sample(t, 0.0, 800.0, 13))
        for (t in 4L..8L) trip.accept(sample(t, 0.0, 0.0, 0))
        val s = trip.snapshot(8000)
        assertEquals(3000L, s.idleMs)
        assertEquals(4000L, s.duration(MotionState.ESS))
        assertEquals(8000L, s.stopMs)
        assertEquals(0.0, s.distanceM!!, 1e-9)
        assertNull(s.avgMovingMph)
    }

    @Test
    fun altitudeNoiseWhileStoppedDoesNotCountAsGain() {
        val trip = TripMetrics()
        trip.start(0, 0)
        for (t in 0L..30L) trip.accept(sample(t, 0.0, altitude = 100 + t.toDouble()))
        val s = trip.snapshot(30000)
        assertEquals(0.0, s.ascentM!!, 1e-9)
        assertEquals(0.0, s.descentM!!, 1e-9)
        assertEquals(107.0, s.minAltitudeM!!, 1e-9)
    }

    @Test
    fun climbingAndDescendingAccumulateIndependently() {
        val trip = TripMetrics()
        for (t in 0L..14L) trip.observeElevationFix(t * 1000, t * 1000, 100.0, 3.0)
        trip.start(15000, 0)
        for (t in 15L..45L) trip.accept(sample(t, altitude = 100.0 + (t - 15) * 2))
        for (t in 46L..75L) trip.accept(sample(t, altitude = 160.0 - (t - 45) * 2))
        val s = trip.snapshot(75000)
        assertTrue(s.ascentM!! > 45.0)
        assertTrue(s.descentM!! > 45.0)
        assertEquals(120.0, s.distanceM!!, 1e-9)
    }

    @Test
    fun gpsRejectsPoorAccuracyAndRequiresDistinctFixes() {
        val f = GpsMotionFilter()
        assertNull(f.accept(1000, 1000, 1.5, 3.0, null))
        assertNull(f.accept(1000, 1000, 1.5, 3.0, .3))
        assertNull(f.accept(1000, 1500, 1.5, 3.0, .3))
        assertEquals(1.5, f.accept(2000, 2000, 1.5, 3.0, .3)!!, 1e-9)
        assertNull(f.accept(2000, 5000, 1.5, 3.0, .3))
        assertNull(f.accept(6000, 6000, .2, 3.0, .3))
        assertEquals(0.0, f.accept(7000, 7000, .2, 3.0, .3)!!, 1e-9)
    }
    @Test
    fun gpsFallbackAllowsRepeatedReasonablyAccurateStopsAndClearMovement() {
        val f = GpsMotionFilter()
        // A single weak zero-speed fix, or repeated reading of the same fix,
        // is not sufficient to classify a stationary vehicle.
        assertNull(f.accept(1000, 1000, 0.0, 8.0, 1.2))
        assertNull(f.accept(1000, 1500, 0.0, 8.0, 1.2))
        assertNull(f.accept(2000, 2000, 0.0, 8.0, 1.2))
        assertEquals(0.0, f.accept(3000, 3000, 0.0, 8.0, 1.2)!!, 1e-9)
        // Movement must exceed twice measured speed uncertainty.
        assertNull(f.accept(4000, 4000, 1.1, 8.0, 1.2))
        assertNull(f.accept(5000, 5000, 3.5, 8.0, 1.2))
        assertEquals(3.5, f.accept(6000, 6000, 3.5, 8.0, 1.2)!!, 1e-9)
        assertNull(f.accept(7000, 7000, 3.5, 25.0, 1.2))
        assertNull(f.accept(8000, 8000, 3.5, 8.0, 2.1))
        assertNull(f.accept(9000, 12000, 3.5, 8.0, 1.2))
    }

    @Test
    fun shutdownRpmIsNotCountedAsIdle() {
        val trip = TripMetrics()
        trip.start(0, 0)
        trip.accept(sample(0, 0.0, 800.0, 13))
        trip.accept(sample(1, 0.0, 800.0, 13))
        trip.accept(sample(2, 0.0, 240.0, 13))
        trip.accept(sample(3, 0.0, null, null, connected = false))
        trip.accept(sample(4, 0.0, null, null, connected = false))
        val result = trip.snapshot(4000)
        assertEquals(1000L, result.idleMs)
        assertEquals(3000L, result.duration(MotionState.STOP_UNKNOWN_ENGINE))
        assertEquals(4000L, result.stopMs)
        assertEquals(1000L, result.disconnectMs)
    }

    @Test
    fun inclinationExtremaOnlyUseAvailableCalibratedSamplesAndResetWithTrip() {
        val trip = TripMetrics()
        trip.start(0L, 0L)
        trip.accept(sample(0))
        assertNull(trip.snapshot(0).minPitchDeg)
        assertNull(trip.snapshot(0).maxRollDeg)
        trip.accept(sample(1).copy(pitchDeg = -8.6, rollDeg = 4.1))
        trip.accept(sample(2).copy(pitchDeg = 12.3, rollDeg = -18.2))
        trip.accept(sample(3).copy(pitchDeg = Double.NaN, rollDeg = null))
        val result = trip.snapshot(3000L)
        assertEquals(-8.6, result.minPitchDeg!!, 1e-9)
        assertEquals(12.3, result.maxPitchDeg!!, 1e-9)
        assertEquals(-18.2, result.minRollDeg!!, 1e-9)
        assertEquals(4.1, result.maxRollDeg!!, 1e-9)
        trip.start(4000L, 4000L)
        assertNull(trip.snapshot(4000L).minPitchDeg)
        assertNull(trip.snapshot(4000L).maxRollDeg)
    }

    @Test
    fun unknownMotionAndEngineOffAreGroupedOnlyForDisplay() {
        val result = TripSnapshot(started = true, elapsedMs = 15000,
            durations = mapOf(
                MotionState.MOVING to 6000L, MotionState.IDLE_PARK to 2000L,
                MotionState.ESS to 1000L, MotionState.ENGINE_OFF to 2000L,
                MotionState.STOP_UNKNOWN_ENGINE to 1000L, MotionState.UNKNOWN to 3000L
            ))
        assertEquals(6000L, result.stopUnknownMs)
        assertEquals(9000L, result.totalStopMs)
        assertEquals(6000L, result.stopMs)
        assertEquals(2000L, result.idleMs)
        assertEquals(result.elapsedMs, result.movingMs + result.totalStopMs)
        assertEquals(result.totalStopMs, result.idleMs + result.stopUnknownMs + result.duration(MotionState.ESS))
        assertEquals(3000L, result.duration(MotionState.UNKNOWN))
    }

    @Test
    fun movingGearIntervalsUseActualGearAndKeepUnknownTime() {
        val trip = TripMetrics()
        trip.start(0, 0)
        val codes = listOf(1, 2, 3, 4, 5, 6, 7, 8, 11, 0, 13, null)
        codes.forEachIndexed { i, gear -> trip.accept(sample(i.toLong(), gear = gear)) }
        trip.accept(sample(12, gear = 1, connected = false))
        trip.accept(sample(13, 0.0, gear = 13))
        trip.accept(sample(14, 0.0, gear = 13))
        trip.accept(sample(15, null))
        trip.end(15000, 15000)
        val result = trip.snapshot(15000)
        for (gear in MovingGear.values().filter { it != MovingGear.UNKNOWN })
            assertEquals(1000L, result.movingGearMs.getValue(gear))
        assertEquals(3000L, result.movingGearMs.getValue(MovingGear.UNKNOWN))
        assertEquals(13000L, result.movingMs)
        assertEquals(result.movingMs, result.movingGearMs.values.sum())
        assertEquals(1000L, result.idleMs)
        assertEquals(1000L, result.stopUnknownMs)
        trip.start(16000, 16000)
        assertTrue(trip.snapshot(16000).movingGearMs.isEmpty())
    }

    @Test
    fun displayedGearSecondsAddUpToDisplayedMovingTime() {
        val result = TripSnapshot(started = true,
            durations = mapOf(MotionState.MOVING to 2900L),
            movingGearMs = mapOf(MovingGear.FIRST to 1600L, MovingGear.SECOND to 1300L))
        val seconds = result.displayedGearMs()
        assertEquals(1000L, seconds.getValue(MovingGear.FIRST))
        assertEquals(1000L, seconds.getValue(MovingGear.SECOND))
        assertEquals(2000L, seconds.values.sum())
        val old = result.copy(movingGearMs = emptyMap()).displayedGearMs()
        assertEquals(2000L, old.getValue(MovingGear.UNKNOWN))
        assertEquals(2000L, old.values.sum())
        // The largest fractional remainders receive any whole seconds needed
        // to match the displayed total.
        val fractional = result.copy(durations = mapOf(MotionState.MOVING to 1800L),
            movingGearMs = mapOf(MovingGear.FIRST to 900L, MovingGear.SECOND to 800L,
                MovingGear.THIRD to 100L)).displayedGearMs()
        assertEquals(1000L, fractional.getValue(MovingGear.FIRST))
        assertEquals(1000L, fractional.values.sum())
    }

    @Test
    fun outsideTemperatureIsTimeWeightedExcludingMissingAndDisconnectedSamples() {
        val trip = TripMetrics()
        trip.start(0L, 0L)
        fun accept(ms: Long, temp: Double?, connected: Boolean = true, speed: Double = 2.0) {
            trip.accept(TripSample(ms, speed, 800.0, 1, connected, outsideTempF = temp))
        }
        accept(0, 40.0)
        accept(500, 50.0)
        accept(2500, 60.0, speed = 0.0)
        accept(3500, null)
        accept(4500, 99.0, connected = false)
        accept(5500, 42.0)
        accept(6500, 44.0)
        accept(10000, 45.0) // long gap must not count
        accept(11000, Double.NaN)
        val result = trip.snapshot(11000)
        assertEquals(40.0, result.minOutsideTempF!!, 1e-9)
        assertEquals(60.0, result.maxOutsideTempF!!, 1e-9)
        assertEquals((40.0 * 500 + 50.0 * 2000 + 42.0 * 1000) / 3500,
            result.avgOutsideTempF!!, 1e-9)
        trip.start(12000, 12000)
        assertNull(trip.snapshot(12000).minOutsideTempF)
        assertNull(trip.snapshot(12000).avgOutsideTempF)
    }


    @Test
    fun rollingElevationBaselineUsesFifteenDistinctFreshQualityFixes() {
        val history = RollingElevationBaseline()
        for (t in 0L..13L) {
            history.observe(t * 1000, t * 1000, 100.0 + t, 3.0)
            history.observe(t * 1000, t * 1000 + 50, 999.0, 3.0) // duplicate
        }
        assertNull(history.baseline(13000))
        history.observe(14000, 14000, 999.0, 20.0) // poor vertical accuracy
        assertNull(history.baseline(14000))
        history.observe(15000, 15000, 114.0, 3.0)
        assertEquals(107.0, history.baseline(15000)!!.altitudeM, 1e-9)
        history.observe(16000, 16000, 115.0, 3.0)
        assertEquals(108.0, history.baseline(16000)!!.altitudeM, 1e-9)
        assertNull(history.baseline(20000)) // latest fix is stale
        history.observe(45000, 45000, 300.0, 3.0)
        assertNull(history.baseline(45000)) // no mixing distant-in-time starts
        history.clear()
        assertNull(history.baseline(45000))
    }

    @Test
    fun fullPreTripHistoryInitializesWithoutCountingSampleDriftAsGainOrLoss() {
        val trip = TripMetrics()
        for (t in 0L..14L) {
            trip.observeElevationFix(t * 1000, t * 1000, 100.0 + t, 3.0)
        }
        trip.start(15000, 15000)
        val initial = trip.snapshot(15000)
        assertEquals(107.0, initial.minAltitudeM!!, 1e-9)
        assertEquals(107.0, initial.maxAltitudeM!!, 1e-9)
        assertEquals(0.0, initial.ascentM!!, 1e-9)
        assertEquals(0.0, initial.descentM!!, 1e-9)
        trip.accept(sample(15, altitude = 107.0))
        assertEquals(0.0, trip.snapshot(15000).descentM!!, 1e-9)
        trip.end(15000, 15000)
        trip.observeElevationFix(16000, 16000, 300.0, 3.0)
        assertEquals(107.0, trip.snapshot(16000).minAltitudeM!!, 1e-9)
    }

    @Test
    fun incompletePreTripHistoryWaitsForFifteenPostStartSamples() {
        val trip = TripMetrics()
        for (t in 0L..9L) trip.observeElevationFix(t * 1000, t * 1000, 500.0, 3.0)
        trip.start(10000, 10000)
        for (t in 10L..23L) {
            trip.observeElevationFix(t * 1000, t * 1000, 100.0, 3.0)
            trip.accept(sample(t, altitude = 100.0))
            val snapshot = trip.snapshot(t * 1000)
            assertNull(snapshot.minAltitudeM)
            assertNull(snapshot.maxAltitudeM)
            assertNull(snapshot.ascentM)
            assertNull(snapshot.descentM)
        }
        trip.observeElevationFix(24000, 24000, 100.0, 3.0)
        trip.accept(sample(24, altitude = 100.0))
        val initialized = trip.snapshot(24000)
        assertEquals(100.0, initialized.minAltitudeM!!, 1e-9)
        assertEquals(100.0, initialized.maxAltitudeM!!, 1e-9)
        assertEquals(0.0, initialized.ascentM!!, 1e-9)
        assertEquals(0.0, initialized.descentM!!, 1e-9)
        assertEquals(28.0, initialized.distanceM!!, 1e-9)
    }

    @Test
    fun gpsSessionResetDiscardsOldStartBaseline() {
        val trip = TripMetrics()
        for (t in 0L..14L) trip.observeElevationFix(t * 1000, t * 1000, 100.0, 3.0)
        trip.clearElevationHistory()
        trip.start(15000, 15000)
        assertNull(trip.snapshot(15000).minAltitudeM)
    }


    @Test
    fun weightedAltitudeUsesCoveredDistanceAndTimeSeparately() {
        val trip = TripMetrics()
        trip.start(0, 0)
        trip.accept(sample(0, speed = 2.0, altitude = 100.0))
        trip.accept(sample(1, speed = 2.0, altitude = 120.0))
        trip.accept(sample(3, speed = 6.0, altitude = 160.0))
        // Missing seven seconds must not enter either weighted average.
        trip.accept(sample(10, speed = 0.0, rpm = 0.0, altitude = 200.0))
        trip.accept(sample(12, speed = 0.0, rpm = 0.0, altitude = 220.0))
        trip.accept(sample(13, speed = 0.0, rpm = 0.0, altitude = null))
        trip.accept(sample(14, speed = 0.0, rpm = 0.0, altitude = 300.0))
        val result = trip.snapshot(14000)
        assertEquals(10.0, result.distanceM!!, 1e-9)
        assertEquals(134.0, result.avgAltitudeDistanceM!!, 1e-9)
        assertEquals(162.0, result.avgAltitudeTimeM!!, 1e-9)
        assertEquals(3000L, result.engineRunningMs!!)
        trip.end(14000, 14000)
        assertEquals(134.0, trip.snapshot(16000).avgAltitudeDistanceM!!, 1e-9)
    }

    @Test
    fun speedPeaksAndTemperatureStatsResetBetweenTrips() {
        val trip = TripMetrics()
        trip.start(0, 0)
        trip.accept(sample(0, speed = 0.0).copy(transmissionTempF = 80.0))
        trip.accept(sample(1, speed = 2.0).copy(transmissionTempF = 100.0))
        trip.observeSpeed(9.0)
        trip.observeSpeed(Double.NaN)
        trip.observeSpeed(-5.0)
        val result = trip.snapshot(1000)
        assertEquals(9.0, result.maxSpeedMps!!, 1e-9)
        assertEquals(80.0, result.minTransmissionTempF!!, 1e-9)
        assertEquals(100.0, result.maxTransmissionTempF!!, 1e-9)
        assertEquals(80.0, result.avgTransmissionTempF!!, 1e-9)
        trip.end(1000, 1000)
        trip.observeSpeed(20.0)
        assertEquals(9.0, trip.snapshot(2000).maxSpeedMps!!, 1e-9)
        trip.start(2000, 2000)
        val reset = trip.snapshot(2000)
        assertNull(reset.maxSpeedMps)
        assertNull(reset.avgAltitudeDistanceM)
        assertNull(reset.avgAltitudeTimeM)
        assertNull(reset.minTransmissionTempF)
        assertNull(reset.engineRunningMs)
    }

    @Test
    fun stoppedTripHasTimeButNoDistanceWeightedAltitude() {
        val trip = TripMetrics()
        trip.start(0, 0)
        trip.accept(sample(0, speed = 0.0, altitude = 100.0))
        trip.accept(sample(1, speed = 0.0, altitude = 120.0))
        val result = trip.snapshot(1000)
        assertNull(result.avgAltitudeDistanceM)
        assertEquals(110.0, result.avgAltitudeTimeM!!, 1e-9)
        assertEquals(0.0, result.maxSpeedMps!!, 1e-9)
    }
}
