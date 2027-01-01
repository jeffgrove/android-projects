package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test

class GaugeSpecTest {
    @Test
    fun nominalIsVerticalAndAllScalesLinear() {
        GaugeSpec.values().forEach {
            assertEquals(0.0, it.angle(it.nominal), 1e-9)
            assertTrue(it.angle(it.minimum) >= -90.0)
            assertTrue(it.angle(it.maximum) <= 90.0)
            assertEquals(it.angle(it.nominal + 1) - it.angle(it.nominal), it.angle(it.nominal) - it.angle(it.nominal - 1), 1e-9)
        }
        assertEquals(-30.0, GaugeSpec.OIL.angle(0.0), 1e-9)
        assertEquals(90.0, GaugeSpec.OIL.angle(120.0), 1e-9)
    }

    @Test
    fun warningsAndEngineOffGuard() {
        assertEquals(GaugeZone.NORMAL, GaugeSpec.COOLANT.zone(210.0, 800.0))
        assertEquals(GaugeZone.CRITICAL, GaugeSpec.COOLANT.zone(248.0, 800.0))
        assertEquals(GaugeZone.CAUTION, GaugeSpec.TRANSMISSION.zone(225.0, 800.0))
        assertEquals(GaugeZone.NORMAL, GaugeSpec.OIL.zone(25.0, 800.0))
        assertEquals(GaugeZone.NORMAL, GaugeSpec.OIL.zone(25.0, 2600.0))
        assertEquals(GaugeZone.CRITICAL, GaugeSpec.OIL.zone(5.0, 800.0))
        assertEquals(GaugeZone.NEUTRAL, GaugeSpec.OIL.zone(0.0, 0.0))
        assertEquals(GaugeZone.NEUTRAL, GaugeSpec.VOLTAGE.zone(12.2, null))
    }
    @Test
    fun oilWarningBoundariesAreIndependentOfRunningRpm() {
        for (rpm in listOf(650.0, 2600.0, 4150.0)) {
            assertEquals(GaugeZone.CRITICAL, GaugeSpec.OIL.zone(9.99, rpm))
            assertEquals(GaugeZone.CAUTION, GaugeSpec.OIL.zone(10.0, rpm))
            assertEquals(GaugeZone.CAUTION, GaugeSpec.OIL.zone(14.99, rpm))
            assertEquals(GaugeZone.NORMAL, GaugeSpec.OIL.zone(15.0, rpm))
            assertEquals(GaugeZone.NORMAL, GaugeSpec.OIL.zone(85.26, rpm))
            assertEquals(GaugeZone.NORMAL, GaugeSpec.OIL.zone(89.99, rpm))
            assertEquals(GaugeZone.CAUTION, GaugeSpec.OIL.zone(90.0, rpm))
            assertEquals(GaugeZone.CAUTION, GaugeSpec.OIL.zone(99.99, rpm))
            assertEquals(GaugeZone.CRITICAL, GaugeSpec.OIL.zone(100.0, rpm))
            assertEquals(GaugeZone.CRITICAL, GaugeSpec.OIL.zone(147.9, rpm))
        }
        for (rpm in listOf(null, 0.0, 37.0, 238.0, 399.0)) {
            assertEquals(GaugeZone.NEUTRAL, GaugeSpec.OIL.zone(0.0, rpm))
            assertEquals(GaugeZone.NEUTRAL, GaugeSpec.OIL.zone(110.0, rpm))
        }
    }

    @Test
    fun referenceBandsStayColoredWithoutVehicleData() {
        for (spec in GaugeSpec.values()) {
            for (rpm in listOf(null, 0.0, 800.0)) {
                val bands = spec.bands(rpm)
                assertTrue(bands.any { it.zone == GaugeZone.NORMAL })
                assertTrue(bands.any { it.zone == GaugeZone.CAUTION })
                assertTrue(bands.any { it.zone == GaugeZone.CRITICAL })
                assertEquals(GaugeZone.NEUTRAL, spec.zone(null, rpm))
            }
        }
    }

    @Test
    fun temperatureWarmupBandsAreGreenWithoutChangingWarningThresholds() {
        for (temp in listOf(40.0, 100.0, 189.9, 210.0, 234.9))
            assertEquals(GaugeZone.NORMAL, GaugeSpec.COOLANT.zone(temp, 800.0))
        assertEquals(GaugeZone.CAUTION, GaugeSpec.COOLANT.zone(235.0, 800.0))
        assertEquals(GaugeZone.CRITICAL, GaugeSpec.COOLANT.zone(248.0, 800.0))
        for (temp in listOf(40.0, 80.0, 159.9, 185.0, 214.9))
            assertEquals(GaugeZone.NORMAL, GaugeSpec.TRANSMISSION.zone(temp, 800.0))
        assertEquals(GaugeZone.CAUTION, GaugeSpec.TRANSMISSION.zone(215.0, 800.0))
        assertEquals(GaugeZone.CRITICAL, GaugeSpec.TRANSMISSION.zone(240.0, 800.0))
        assertFalse(GaugeSpec.COOLANT.bands(null).any { it.zone == GaugeZone.NEUTRAL })
        assertFalse(GaugeSpec.TRANSMISSION.bands(null).any { it.zone == GaugeZone.NEUTRAL })
    }

}
