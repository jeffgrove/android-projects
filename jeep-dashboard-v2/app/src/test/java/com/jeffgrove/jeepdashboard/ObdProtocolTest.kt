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
        assertEquals("800 rpm", LiveField.RPM.format(ObdProtocol.unsigned(requireNotNull(data))))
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
    fun standardUnitConversion() {
        assertEquals("62.1 mph", LiveField.SPEED.format(100))
        assertEquals("194 °F", LiveField.COOLANT.format(130))
        assertEquals("68 °F", LiveField.INTAKE.format(60))
        assertEquals("100.0 %", LiveField.LOAD.format(255))
        assertEquals("0.0 %", LiveField.THROTTLE.format(0))
        assertEquals("14.00 V", LiveField.VOLTAGE.format(14000))
    }

    @Test
    fun transmissionUsesVerifiedTcmDidAndFormula() {
        val positive = ObdProtocol.transmission("7E9 04 62 04 FE 78")
        assertEquals(120, positive.raw)
        assertEquals("176 °F", LiveField.TRANSMISSION.format(requireNotNull(positive.raw)))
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
}
