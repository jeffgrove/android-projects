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
        assertEquals(-54.0, GaugeSpec.OIL.angle(0.0), 1e-9)
    }

    @Test
    fun warningsAndEngineOffGuard() {
        assertEquals(GaugeZone.NORMAL, GaugeSpec.COOLANT.zone(210.0, 800.0))
        assertEquals(GaugeZone.CRITICAL, GaugeSpec.COOLANT.zone(248.0, 800.0))
        assertEquals(GaugeZone.CAUTION, GaugeSpec.TRANSMISSION.zone(225.0, 800.0))
        assertEquals(GaugeZone.NORMAL, GaugeSpec.OIL.zone(25.0, 800.0))
        assertEquals(GaugeZone.CAUTION, GaugeSpec.OIL.zone(25.0, 2600.0))
        assertEquals(GaugeZone.CRITICAL, GaugeSpec.OIL.zone(5.0, 800.0))
        assertEquals(GaugeZone.NEUTRAL, GaugeSpec.OIL.zone(0.0, 0.0))
        assertEquals(GaugeZone.NEUTRAL, GaugeSpec.VOLTAGE.zone(12.2, null))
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

}
