package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test

class GaugeExtremaTest {
    @Test
    fun warmupDoesNotCountAndLaterExcursionsDo() {
        var range: GaugeExtrema? = null
        for (value in listOf(50.0, 100.0, 180.0, 245.0)) {
            range = accumulateGaugeExtrema(LiveField.COOLANT, range, value, 800.0)
            assertNull(range)
        }
        range = accumulateGaugeExtrema(LiveField.COOLANT, range, 210.0, 800.0)
        assertEquals(GaugeExtrema(210.0, 210.0), range)
        range = accumulateGaugeExtrema(LiveField.COOLANT, range, 252.0, 800.0)
        range = accumulateGaugeExtrema(LiveField.COOLANT, range, 180.0, 800.0)
        assertEquals(GaugeExtrema(180.0, 252.0), range)
        assertEquals(range, accumulateGaugeExtrema(LiveField.COOLANT, range, null, 800.0))
        assertEquals(range, accumulateGaugeExtrema(LiveField.COOLANT, range, Double.NaN, 800.0))
    }

    @Test
    fun pressureRequiresRunningEngineAndInitialGreen() {
        assertNull(accumulateGaugeExtrema(LiveField.OIL, null, 31.0, null))
        assertNull(accumulateGaugeExtrema(LiveField.OIL, null, 31.0, 0.0))
        assertNull(accumulateGaugeExtrema(LiveField.OIL, null, 0.0, 238.0))
        assertEquals(GaugeExtrema(25.0, 25.0), accumulateGaugeExtrema(LiveField.OIL, null, 25.0, 2600.0))
        val range = accumulateGaugeExtrema(LiveField.OIL, null, 25.0, 800.0)
        assertEquals(GaugeExtrema(25.0, 25.0), range)
        assertEquals(range, accumulateGaugeExtrema(LiveField.OIL, range, 0.0, 0.0))
        assertEquals(range, accumulateGaugeExtrema(LiveField.OIL, range, 0.0, null))
        assertEquals(range, accumulateGaugeExtrema(LiveField.OIL, range, 0.0, 37.0))
        assertEquals(GaugeExtrema(25.0, 105.0), accumulateGaugeExtrema(LiveField.OIL, range, 105.0, 4150.0))
        assertEquals(GaugeExtrema(5.0, 25.0), accumulateGaugeExtrema(LiveField.OIL, range, 5.0, 2600.0))
    }

    @Test
    fun voltageAndOtherNumericFields() {
        assertNull(accumulateGaugeExtrema(LiveField.VOLTAGE, null, 12.2, 800.0))
        val range = accumulateGaugeExtrema(LiveField.VOLTAGE, null, 13.8, 800.0)
        assertEquals(GaugeExtrema(13.8, 13.8), range)
        assertEquals(range, accumulateGaugeExtrema(LiveField.VOLTAGE, range, 12.0, 0.0))
        assertEquals(GaugeExtrema(11.5, 13.8), accumulateGaugeExtrema(LiveField.VOLTAGE, range, 11.5, 800.0))
        assertNull(accumulateGaugeExtrema(LiveField.INTAKE, null, 60.0, 0.0))
        assertEquals(GaugeExtrema(60.0, 60.0), accumulateGaugeExtrema(LiveField.INTAKE, null, 60.0, 800.0))
        assertEquals(GaugeExtrema(44.6, 44.6),
            accumulateGaugeExtrema(LiveField.OUTSIDE, null, 44.6, 800.0))
        assertNull(accumulateGaugeExtrema(LiveField.OUTSIDE, null, null, 800.0))
        assertNull(accumulateGaugeExtrema(LiveField.GEAR, null, 1.0, 800.0))
    }
    @Test
    fun transmissionExtremaStillExcludeWarmupDespiteGreenDisplayBand() {
        assertNull(accumulateGaugeExtrema(LiveField.TRANSMISSION, null, 159.9, 800.0))
        val range = accumulateGaugeExtrema(LiveField.TRANSMISSION, null, 160.0, 800.0)
        assertEquals(GaugeExtrema(160.0, 160.0), range)
        assertEquals(GaugeExtrema(150.0, 160.0),
            accumulateGaugeExtrema(LiveField.TRANSMISSION, range, 150.0, 800.0))
    }


    @Test
    fun bothThrottlePositionsHaveIndependentExtrema() {
        assertTrue(LiveField.THROTTLE in gaugeDetailFields)
        assertTrue(LiveField.RELATIVE_THROTTLE in gaugeDetailFields)
        assertEquals(GaugeExtrema(5.0, 5.0),
            accumulateGaugeExtrema(LiveField.RELATIVE_THROTTLE, null, 5.0, 800.0))
        assertNull(accumulateGaugeExtrema(LiveField.FUEL_RATE, null, 1.0, 800.0))
    }

}
