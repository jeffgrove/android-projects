package com.jeffgrove.jeepdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripMetricsTest {
    private fun seconds(t: Long) = t * 1_000_000_000L

    private fun sample(
        t: Long,
        speed: Double? = 2.0,
        horizontal: Double? = 3.0,
        altitude: Double? = 100.0,
        vertical: Double? = 3.0
    ) = TripSample(seconds(t), speed, horizontal, altitude, vertical)

    @Test
    fun startsWithNoGpsValuesThenIntegratesSpeedAndFreezesWhenEnded() {
        val trip = TripMetrics()
        trip.start(seconds(0))
        assertNull(trip.snapshot(seconds(0)).distanceM)
        trip.accept(sample(1))
        trip.accept(sample(2))
        trip.accept(sample(3))
        assertEquals(4.0, trip.snapshot(seconds(3)).distanceM!!, 1e-9)
        trip.end(seconds(4))
        trip.accept(sample(5))
        val done = trip.snapshot(seconds(60))
        assertFalse(done.running)
        assertTrue(done.started)
        assertEquals(4L, done.elapsedSeconds)
        assertEquals(4.0, done.distanceM!!, 1e-9)
        trip.reset()
        assertFalse(trip.snapshot(seconds(60)).started)
    }

    @Test
    fun invalidAndMissingGpsDoNotBridgeGaps() {
        val trip = TripMetrics()
        trip.start(seconds(0))
        trip.accept(sample(1))
        trip.accept(sample(2))
        trip.accept(sample(3, horizontal = 50.0))
        trip.accept(sample(4))
        trip.accept(sample(20))
        trip.accept(sample(21))
        trip.accept(sample(21)) // duplicate
        trip.accept(sample(19)) // out of order
        assertEquals(4.0, trip.snapshot(seconds(21)).distanceM!!, 1e-9)
        trip.breakSegment()
        trip.accept(sample(22))
        assertEquals(4.0, trip.snapshot(seconds(22)).distanceM!!, 1e-9)
    }

    @Test
    fun stationaryFixesDoNotProduceDistanceOrElevationGain() {
        val trip = TripMetrics()
        trip.start(seconds(0))
        for (t in 1L..30L) trip.accept(sample(t, speed = 0.1, altitude = 100.0 + t))
        val reading = trip.snapshot(seconds(30))
        assertEquals(0.0, reading.distanceM!!, 1e-9)
        assertEquals(0.0, reading.ascentM!!, 1e-9)
        assertEquals(0.0, reading.descentM!!, 1e-9)
    }

    @Test
    fun ascentAndDescentAccumulateSeparately() {
        val trip = TripMetrics()
        trip.start(seconds(0))
        for (t in 1L..31L) trip.accept(sample(t, altitude = 100.0 + (t - 1) * 2.0))
        for (t in 32L..61L) trip.accept(sample(t, altitude = 160.0 - (t - 31) * 2.0))
        val reading = trip.snapshot(seconds(61))
        assertTrue(reading.ascentM!! > 45.0)
        assertTrue(reading.descentM!! > 45.0)
        assertEquals(120.0, reading.distanceM!!, 1e-9)
    }

    @Test
    fun missingAltitudeIsNotZero() {
        val trip = TripMetrics()
        trip.start(seconds(0))
        trip.accept(sample(1, altitude = null))
        trip.accept(sample(2, vertical = null))
        assertNull(trip.snapshot(seconds(2)).ascentM)
        assertNull(trip.snapshot(seconds(2)).descentM)
    }
}
