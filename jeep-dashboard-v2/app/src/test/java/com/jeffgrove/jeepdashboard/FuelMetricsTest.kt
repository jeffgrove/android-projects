package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test

class FuelMetricsTest {
    @Test
    fun capacityInstantEconomyAndIndicatedPower() {
        assertEquals(10.75, estimatedFuelRemaining(21.5, 50.0)!!, 1e-10)
        assertNull(estimatedFuelRemaining(null, 50.0))
        assertNull(estimatedFuelRemaining(21.5, 101.0))
        assertEquals(25.0, instantFuelEconomy(50.0, 2.0)!!, 1e-10)
        assertEquals(0.0, instantFuelEconomy(0.0, 1.0)!!, 1e-10)
        assertNull(instantFuelEconomy(50.0, 0.0))
        assertNull(instantFuelEconomy(null, 2.0))
        assertEquals(129.0, calculatedEngineTorque(50.0, 258.0)!!, 1e-10)
        assertEquals(129.0, calculatedHorsepower(129.0, 5252.113)!!, 1e-10)
        assertEquals(-25.8, calculatedEngineTorque(-10.0, 258.0)!!, 1e-10)
        assertNull(calculatedEngineTorque(null, 258.0))
        assertNull(calculatedHorsepower(129.0, null))
    }

    @Test
    fun integratesKnownIntervalsAndExcludesGaps() {
        val metrics = FuelTripMetrics()
        metrics.accept(0L, 2.0, MotionState.MOVING, 0.0, true)
        assertNull(metrics.snapshot().usedGal)
        for (i in 1..60) {
            metrics.accept(i * 1000L, 2.0, MotionState.MOVING, i / 60.0, true)
        }
        assertEquals(2.0 / 60.0, metrics.snapshot().usedGal!!, 1e-10)
        assertEquals(30.0, metrics.snapshot().avgMpg!!, 1e-10)
        assertFalse(metrics.snapshot().hasGaps)
        metrics.accept(61_000L, 2.0, MotionState.IDLE_PARK, 1.0, true)
        metrics.accept(62_000L, 2.0, MotionState.IDLE_PARK, 1.0, true)
        assertEquals(2.0 / 3600.0, metrics.snapshot().idleGal!!, 1e-10)
        val before = metrics.snapshot()
        metrics.accept(63_000L, null, MotionState.UNKNOWN, 1.0, false)
        metrics.accept(90_000L, 2.0, MotionState.MOVING, 1.5, true)
        assertEquals(before.usedGal, metrics.snapshot().usedGal)
        assertEquals(before.avgMpg, metrics.snapshot().avgMpg)
        assertTrue(metrics.snapshot().hasGaps)
        metrics.accept(91_000L, 0.0, MotionState.MOVING, 1.51, true)
        assertEquals(before.usedGal!! + 1.0 / 3600.0, metrics.snapshot().usedGal!!, 1e-10)
        metrics.reset()
        assertNull(metrics.snapshot().usedGal)
        assertNull(metrics.snapshot().avgMpg)
        assertFalse(metrics.snapshot().hasGaps)
    }

    @Test
    fun newNumericDataFieldsHaveIndependentExtrema() {
        val fields = listOf(LiveField.ACTUAL_TORQUE, LiveField.IGNITION_TIMING,
            LiveField.BAROMETRIC_PRESSURE, LiveField.MANIFOLD_PRESSURE)
        for (field in fields) {
            assertEquals(GaugeExtrema(10.0, 20.0), accumulateGaugeExtrema(field,
                accumulateGaugeExtrema(field, null, 20.0, 900.0), 10.0, 1000.0))
        }
        assertNull(accumulateGaugeExtrema(LiveField.ENGINE_RUNTIME, null, 120.0, 900.0))
        assertEquals(GaugeExtrema(-5.0, 20.0), extendGaugeExtrema(GaugeExtrema(10.0, 20.0), -5.0))
    }
}
