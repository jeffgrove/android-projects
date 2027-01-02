package com.jeffgrove.jeepdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdProtocolTest {
    @Test
    fun standardPidMatchesPcmAndExactDataLength() {
        val reply = "SEARCHING...\r7E9 04 41 0C 00 00\r7E8 04 41 0C 0C 80 00 00 00"
        val data = ObdProtocol.standardData(reply, 0x0C, 2)
        assertEquals(listOf(0x0C, 0x80), data)
        assertEquals("800", LiveField.RPM.format(ObdProtocol.unsigned(requireNotNull(data))))
        assertNull(ObdProtocol.standardData("7E9 04 41 0C 0C 80", 0x0C, 2))
        assertNull(ObdProtocol.standardData("7E8 04 41 0D 0C 80", 0x0C, 2))
        assertNull(ObdProtocol.standardData("7E8 04 41 0C 0C", 0x0C, 2))
        assertNull(ObdProtocol.standardData("7E8 05 41 0C 0C 80 00", 0x0C, 2))
        assertNull(ObdProtocol.standardData("NO DATA", 0x0C, 2))
    }

    @Test
    fun supportedBitmapDecodesHighAndLowBits() {
        val bank = ObdProtocol.supportedPids("7E8 06 41 00 80 00 00 01", 0x00)
        assertEquals(setOf(1, 32), bank)
        assertEquals(setOf(0x42), ObdProtocol.supportedPids("7E806414040000000", 0x40))
        assertEquals(emptySet<Int>(), ObdProtocol.supportedPids("7E8 06 41 20 00 00 00 00", 0x20))
        assertNull(ObdProtocol.supportedPids("7E9 06 41 00 80 00 00 01", 0x00))
    }

    @Test
    fun originalPcmOutsideTempRemainsAvailableForComparison() {
        val field = LiveField.PCM_OUTSIDE
        assertEquals(0x46, field.pid)
        assertEquals(1, field.dataBytes)
        assertEquals("PCM Outside Temp", field.label)
        assertEquals("f", field.unit)
        assertEquals(setOf(0x42, 0x46),
            ObdProtocol.supportedPids("7E8 06 41 40 44 00 00 00", 0x40))
        val data = ObdProtocol.standardData("7E8 03 41 46 2F", 0x46, 1)
        assertEquals(listOf(47), data)
        assertEquals(44.6, field.numeric(ObdProtocol.unsigned(requireNotNull(data))), 1e-9)
        assertEquals("45", field.format(47))
        assertEquals("-40", field.format(0))
        assertNull(ObdProtocol.standardData("NO DATA", 0x46, 1))
        assertNull(ObdProtocol.standardData("7E8 03 41 0F 2F", 0x46, 1))
    }

    @Test
    fun standardUnitConversion() {
        assertEquals("62.1", LiveField.SPEED.format(100))
        assertEquals("194", LiveField.COOLANT.format(130))
        assertEquals("68", LiveField.INTAKE.format(60))
        assertEquals("100.0", LiveField.LOAD.format(255))
        assertEquals("0.0", LiveField.THROTTLE.format(0))
        assertEquals("14.0", LiveField.VOLTAGE.format(14000))
        assertEquals("50.2", LiveField.RELATIVE_THROTTLE.format(128))
    }

    @Test
    fun transmissionUsesVerifiedTcmDidAndFormula() {
        val positive = ObdProtocol.transmission("7E9 04 62 04 FE 78")
        assertEquals(120, positive.raw)
        assertEquals("176", LiveField.TRANSMISSION.format(requireNotNull(positive.raw)))
        assertFalse(positive.explicitlyRejected)
        assertNull(ObdProtocol.transmission("7E8 04 62 04 FE 78").raw)
        assertNull(ObdProtocol.transmission("7E9 04 62 04 FF 78").raw)
        assertNull(ObdProtocol.transmission("7E9 04 62 04 FE FF").raw)
        assertNull(ObdProtocol.transmission("NO DATA").raw)
        assertTrue(ObdProtocol.transmission("7E9 03 7F 22 31").explicitlyRejected)
        assertFalse(ObdProtocol.transmission("7E9 03 7F 22 78").explicitlyRejected)
        assertEquals(120, ObdProtocol.transmission(
            "7E9 03 7F 22 78\n7E9 04 62 04 FE 78"
        ).raw)
    }

    @Test
    fun multiFrameReplyMustBeCompleteAndInOrder() {
        val first = "7E9 10 09 62 04 FE 78 01 02"
        val last = "7E9 21 03 04 05 00 00 00 00"
        assertEquals(120, ObdProtocol.transmission("$first\n$last").raw)
        assertNull(ObdProtocol.transmission(first).raw)
        assertNull(ObdProtocol.transmission("$first\n7E9 22 03 04 05").raw)
        assertNull(ObdProtocol.transmission("$first\n7E9 21 03").raw)
    }
    @Test
    fun gearAndOilUseVerifiedIdentifiersAndEcus() {
        assertEquals("N", LiveField.GEAR.format(requireNotNull(ObdProtocol.gear("7E9 04 62 55 03 20").raw)))
        assertEquals("R", LiveField.GEAR.format(requireNotNull(ObdProtocol.gear("7E9 04 62 55 03 1B").raw)))
        assertEquals("P", LiveField.GEAR.format(requireNotNull(ObdProtocol.gear("7E9 04 62 55 03 0D").raw)))
        assertEquals("8", LiveField.GEAR.format(requireNotNull(ObdProtocol.gear("7E9 04 62 55 03 08").raw)))
        assertNull(ObdProtocol.gear("7E8 04 62 55 03 08").raw)
        assertNull(ObdProtocol.gear("7E9 04 62 55 03 FF").raw)
        assertEquals(31.32, LiveField.OIL.numeric(requireNotNull(ObdProtocol.oil("7E8 04 62 02 2A 36").raw)), 1e-9)
        assertNull(ObdProtocol.oil("7E9 04 62 02 2A 36").raw)
        assertTrue(ObdProtocol.oil("7E8 03 7F 22 31").explicitlyRejected)
    }

    @Test
    fun diagnosticCodesDistinguishEmptyAndMissingReplies() {
        assertEquals(emptyList<String>(), ObdProtocol.faultCodes("7E8 02 43 00", ObdProtocol.PCM, 3))
        assertEquals(listOf("P0301"), ObdProtocol.faultCodes("7E8 04 43 01 03 01", ObdProtocol.PCM, 3))
        assertEquals(listOf("U0100"), ObdProtocol.faultCodes("7E9 04 47 01 C1 00", ObdProtocol.TCM, 7))
        assertNull(ObdProtocol.faultCodes("7E8 04 43 02 03 01", ObdProtocol.PCM, 3))
        assertNull(ObdProtocol.faultCodes("NO DATA", ObdProtocol.PCM, 3))
    }
    @Test
    fun knownFaultsAreNotClearedByMissingReplies() {
        val previous = mapOf("PCM Stored" to listOf("P0301"), "TCM Pending" to listOf("P0700"))
        val incomplete = mergeFaultCodes(previous, mapOf("PCM Stored" to null))
        assertEquals(previous, incomplete)
        val clearedPcm = mergeFaultCodes(incomplete, mapOf("PCM Stored" to emptyList()))
        assertEquals(emptyList<String>(), clearedPcm["PCM Stored"])
        assertEquals(listOf("P0700"), clearedPcm["TCM Pending"])
        val clearedAll = mergeFaultCodes(clearedPcm, mapOf("TCM Pending" to emptyList()))
        assertFalse(clearedAll.values.any { !it.isNullOrEmpty() })
    }
    @Test
    fun numericReadingsAreUnitlessWithLowercaseTitleUnits() {
        assertEquals("f", LiveField.COOLANT.unit)
        assertEquals("v", LiveField.VOLTAGE.unit)
        assertEquals("rpm", LiveField.RPM.unit)
        assertEquals("psi", LiveField.OIL.unit)
        assertEquals("31", LiveField.OIL.formatNumber(31.32))
        assertEquals("—", LiveField.VOLTAGE.formatNumber(null))
        assertEquals("%", LiveField.LOAD.unit)
        assertEquals("", LiveField.GEAR.unit)
    }
    @Test
    fun experimentalPidsUseStandardUnitsAndAgreedPollingIntervals() {
        assertEquals(0x45, LiveField.RELATIVE_THROTTLE.pid)
        assertEquals(1000L, LiveField.RELATIVE_THROTTLE.intervalMs)
        assertFalse(LiveField.RELATIVE_THROTTLE.logOnly)
        assertEquals(19, logOnlyFields.size)
        val fast = setOf(LiveField.FUEL_RATE, LiveField.ACTUAL_TORQUE, LiveField.ENGINE_RUNTIME)
        assertEquals(fast, logOnlyFields.filter { it.intervalMs == 1000L }.toSet())
        assertTrue(logOnlyFields.all { it.logOnly && it.pid != null })
        assertTrue(logOnlyFields.filter { it !in fast }.all { it.intervalMs == 30_000L && it.backgroundPoll })
        assertTrue(fast.all { !it.backgroundPoll })
        assertEquals(2500L, LiveField.FUEL_RATE.freshnessMs)
        assertEquals(2500L, LiveField.ACTUAL_TORQUE.freshnessMs)
        assertEquals(3500L, LiveField.ENGINE_RUNTIME.freshnessMs)
        assertEquals(logOnlyFields.size, logOnlyFields.map { it.pid }.distinct().size)
        assertEquals(logOnlyFields.size, logOnlyFields.map { it.logOnlyColumn }.distinct().size)
        assertEquals(212.0, LiveField.OIL_TEMP.numeric(140), 1e-9)
        assertEquals(100.0, LiveField.FUEL_LEVEL.numeric(255), 1e-9)
        assertEquals(1.0 / 3.785411784, LiveField.FUEL_RATE.numeric(20), 1e-9)
        assertEquals(300.0, LiveField.ENGINE_RUNTIME.numeric(300), 1e-9)
        assertEquals(100.0, LiveField.ACCELERATOR_PEDAL.numeric(255), 1e-9)
        assertEquals(25.0, LiveField.ACTUAL_TORQUE.numeric(150), 1e-9)
        assertEquals(-25.0, LiveField.REQUESTED_TORQUE.numeric(100), 1e-9)
        assertEquals(737.562149277, LiveField.REFERENCE_TORQUE.numeric(1000), 1e-8)
        assertEquals(14.503773773, LiveField.BAROMETRIC_PRESSURE.numeric(100), 1e-9)
        assertEquals(7.2518868865, LiveField.MANIFOLD_PRESSURE.numeric(50), 1e-9)
        assertEquals(43.511321319, LiveField.FUEL_PRESSURE.numeric(100), 1e-9)
        assertEquals(12.0, LiveField.IGNITION_TIMING.numeric(152), 1e-9)
        assertEquals(0.0, LiveField.SHORT_FUEL_TRIM_1.numeric(128), 1e-9)
        assertEquals(-25.0, LiveField.SHORT_FUEL_TRIM_2.numeric(96), 1e-9)
        assertEquals(25.0, LiveField.LONG_FUEL_TRIM_1.numeric(160), 1e-9)
        assertEquals(-100.0, LiveField.LONG_FUEL_TRIM_2.numeric(0), 1e-9)
        assertEquals(860.0, LiveField.CATALYST_TEMP_1.numeric(5000), 1e-9)
        assertEquals(860.0, LiveField.CATALYST_TEMP_2.numeric(5000), 1e-9)
    }

    @Test
    fun torqueDiscoveryBankAndTwoByteExperimentalReplies() {
        assertEquals(setOf(0x61, 0x62, 0x63),
            ObdProtocol.supportedPids("7E8 06 41 60 E0 00 00 00", 0x60))
        val field = LiveField.FUEL_RATE
        val data = ObdProtocol.standardData("7E8 04 41 5E 00 14", requireNotNull(field.pid), field.dataBytes)
        assertEquals(listOf(0, 20), data)
        assertEquals(1.0 / 3.785411784, field.numeric(ObdProtocol.unsigned(requireNotNull(data))), 1e-9)
        assertNull(ObdProtocol.standardData("7E8 03 41 5E 14", 0x5E, 2))
        assertNull(ObdProtocol.standardData("7E9 04 41 5E 00 14", 0x5E, 2))
    }

}
