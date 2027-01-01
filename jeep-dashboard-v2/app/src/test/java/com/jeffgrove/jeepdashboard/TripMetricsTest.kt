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
        assertEquals(100.0, s.minAltitudeM!!, 1e-9)
    }

    @Test
    fun climbingAndDescendingAccumulateIndependently() {
        val trip = TripMetrics()
        trip.start(0, 0)
        for (t in 0L..30L) trip.accept(sample(t, altitude = 100.0 + t * 2))
        for (t in 31L..60L) trip.accept(sample(t, altitude = 160.0 - (t - 30) * 2))
        val s = trip.snapshot(60000)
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

}
