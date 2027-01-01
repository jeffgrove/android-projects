package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test

class InclinationGaugeTest {
    @Test
    fun signedPitchBoundariesAndRollBoundaries() {
        val config = InclinationConfig()
        assertTrue(config.valid())
        val pitch = config.pitchSpec()
        assertEquals(GaugeZone.NORMAL, pitch.zone(-27.999))
        assertEquals(GaugeZone.CAUTION, pitch.zone(-28.0))
        assertEquals(GaugeZone.CAUTION, pitch.zone(-32.999))
        assertEquals(GaugeZone.CRITICAL, pitch.zone(-33.0))
        assertEquals(GaugeZone.NORMAL, pitch.zone(29.999))
        assertEquals(GaugeZone.CAUTION, pitch.zone(30.0))
        assertEquals(GaugeZone.CAUTION, pitch.zone(35.999))
        assertEquals(GaugeZone.CRITICAL, pitch.zone(36.0))
        for (sign in listOf(-1, 1)) {
            val roll = config.rollSpec()
            assertEquals(GaugeZone.NORMAL, roll.zone(sign * 19.999))
            assertEquals(GaugeZone.CAUTION, roll.zone(sign * 20.0))
            assertEquals(GaugeZone.CAUTION, roll.zone(sign * 23.999))
            assertEquals(GaugeZone.CRITICAL, roll.zone(sign * 24.0))
        }
        assertEquals(GaugeZone.NEUTRAL, pitch.zone(null))
        assertEquals(GaugeZone.NEUTRAL, pitch.zone(Double.NaN))
        assertEquals(GaugeZone.CRITICAL, pitch.zone(-45.0))
        assertEquals(GaugeZone.CRITICAL, pitch.zone(45.0))
        for (spec in listOf(config.pitchSpec(), config.rollSpec())) {
            val bands = spec.bands()
            assertEquals(-spec.limit.toDouble(), bands.first().lower, 1e-9)
            assertEquals(spec.limit.toDouble(), bands.last().upper, 1e-9)
            bands.zipWithNext().forEach { (a, b) -> assertEquals(a.upper, b.lower, 1e-9) }
        }
    }

    @Test
    fun invalidConfigCannotInvertOrExceedBands() {
        assertFalse(InclinationConfig(rollWarning = 24.0).valid())
        assertFalse(InclinationConfig(pitchDownCritical = 40.0).valid())
        assertFalse(InclinationConfig(pitchUpWarning = Double.NaN).valid())
        assertFalse(InclinationConfig(pitchDownWarning = -1.0).valid())
    }

    @Test
    fun bothWarningSizesAre115PercentAndOnlyRedBlinks() {
        assertEquals(1.15f, GaugeZone.CAUTION.enlargement, 0f)
        assertEquals(1.15f, GaugeZone.CRITICAL.enlargement, 0f)
        for (zone in listOf(GaugeZone.NORMAL, GaugeZone.NEUTRAL, GaugeZone.CAUTION)) {
            for (ms in listOf(0L, 499L, 500L, 999L, 1000L)) assertTrue(zone.numberVisible(ms))
        }
        assertTrue(GaugeZone.CRITICAL.numberVisible(0))
        assertTrue(GaugeZone.CRITICAL.numberVisible(499))
        assertFalse(GaugeZone.CRITICAL.numberVisible(500))
        assertFalse(GaugeZone.CRITICAL.numberVisible(999))
        assertTrue(GaugeZone.CRITICAL.numberVisible(1000))
    }
}
