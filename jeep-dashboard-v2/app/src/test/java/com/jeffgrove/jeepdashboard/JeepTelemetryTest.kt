package com.jeffgrove.jeepdashboard

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class JeepTelemetryTest {
    private val sample = """4C7 10 22 62 20 02 00 0B 01
        |4C7 21 00 00 01 00 05 01 FE
        |4C7 22 D0 01 00 00 01 80 00
        |4C7 23 00 80 00 00 AA A1 00
        |4C7 24 AA AA 3C FD C2 2E 3D""".trimMargin()

    @Test
    fun captureIpcAndTcmDecoding() {
        val ipc = "4C2 10 08 62 02 00 2C 50 04\n4C2 21 C8 01 02 00 2C 50 04"
        val ambient = ObdProtocol.jeepScalar(ipc, JeepDid.OUTSIDE)
        assertEquals(80, ambient.raw)
        assertEquals("40", LiveField.OUTSIDE.format(requireNotNull(ambient.raw)))
        assertNull(ObdProtocol.jeepScalar(ipc.lineSequence().first(), JeepDid.OUTSIDE).raw)
        assertNull(ObdProtocol.jeepScalar(ipc.replace("4C2", "7E8"), JeepDid.OUTSIDE).raw)
        assertNull(ObdProtocol.jeepScalar(ipc.replace("62 02 00", "62 02 01"), JeepDid.OUTSIDE).raw)
        assertEquals("4.000", LiveField.LOW_RANGE_RATIO.format(requireNotNull(
            ObdProtocol.jeepScalar("7E9 05 62 55 52 0F A0", JeepDid.LOW_RANGE_RATIO).raw)))
        assertEquals("4WD Part Time", LiveField.TRANSFER_CASE.format(requireNotNull(
            ObdProtocol.jeepScalar("7E9 04 62 50 3D 06", JeepDid.TRANSFER_STATUS).raw)))
        assertEquals("Unknown (02)", transferCaseLabel(2))
        assertNull(ObdProtocol.jeepScalar("7E9 05 62 50 3D 06 00", JeepDid.TRANSFER_STATUS).raw)
    }

    @Test
    fun capturedAbsAnalogBlockAndMalformedFrames() {
        val data = requireNotNull(ObdProtocol.jeepBlock(sample, JeepDid.ABS_ANALOG).data)
        assertEquals(31, data.size)
        val analog = AbsAnalog(data)
        assertEquals(11, analog.longitudinalRaw)
        assertEquals(0, analog.lateralRaw)
        assertEquals(5, analog.yawRaw)
        assertEquals(-304, analog.steeringRaw)
        assertEquals(0.2992, requireNotNull(analog.longitudinalMps2), 1e-9)
        assertEquals(0.49, requireNotNull(analog.yawDegPerSecond), 1e-9)
        assertEquals(-30.4 / 15, requireNotNull(analog.frontWheelDeg), 1e-9)
        assertNull(ObdProtocol.jeepBlock(sample.substringBeforeLast("\n"), JeepDid.ABS_ANALOG).data)
        assertNull(ObdProtocol.jeepBlock(sample.replace("4C7 22", "4C7 25"), JeepDid.ABS_ANALOG).data)
        assertNull(ObdProtocol.jeepBlock(sample.replace("4C7", "4C2"), JeepDid.ABS_ANALOG).data)
        assertNull(ObdProtocol.jeepBlock(sample, JeepDid.ABS_OFFSETS).data)
        assertTrue(ObdProtocol.jeepBlock("4C7 03 7F 22 31", JeepDid.ABS_ANALOG).explicitlyRejected)
        val invalid = AbsAnalog(data.toMutableList().apply { this[2] = 0; this[11] = 0 })
        assertNull(invalid.longitudinalMps2)
        assertNull(invalid.frontWheelDeg)
        assertEquals(-304, invalid.steeringRaw)
    }

    @Test
    fun capturedOffsetsAndSteeringResolution() {
        val reply = """4C7 10 18 62 20 07 00 07 01
            |4C7 21 00 08 01 00 05 01 00
            |4C7 22 11 01 00 0D 01 80 00
            |4C7 23 00 80 00 00 00 00 00""".trimMargin()
        val offsets = AbsOffsets(requireNotNull(ObdProtocol.jeepBlock(reply, JeepDid.ABS_OFFSETS).data))
        assertEquals(0.1904, requireNotNull(offsets.longitudinalMps2), 1e-9)
        assertEquals(0.2176, requireNotNull(offsets.lateralMps2), 1e-9)
        assertEquals(0.625, requireNotNull(offsets.yawDegPerSecond), 1e-9)
        assertEquals("-15.2", JeepCalibration.steeringDisplay(-15.21))
        assertEquals("15.2", JeepCalibration.steeringDisplay(15.23))
        assertEquals("0.0", JeepCalibration.steeringDisplay(-0.01))
        assertEquals("—", JeepCalibration.steeringDisplay(null))
    }

    @Test
    fun pitchRollEstimateIsLowSpeedOnlyAndResetsOnInvalid() {
        val data = requireNotNull(ObdProtocol.jeepBlock(sample, JeepDid.ABS_ANALOG).data)
        val analog = AbsAnalog(data)
        val filter = JeepInclinationEstimator()
        val initial = requireNotNull(filter.accept(analog, 0.0, 1000))
        assertTrue(initial.pitch in 1.7..1.8)
        assertEquals(0.0, initial.roll, 1e-9)
        assertNull(filter.accept(analog, 30.0, 2000))
        assertNull(filter.accept(analog, null, 3000))
        val changed = AbsAnalog(data.toMutableList().apply { this[0] = 0xFF; this[1] = 0xED })
        val next = requireNotNull(filter.accept(changed, 0.0, 4000))
        assertTrue(next.pitch in -3.1..-2.9)
        assertNull(filter.accept(AbsAnalog(data.toMutableList().apply { this[5] = 0 }), 0.0, 5000))
        assertNull(JeepInclinationEstimator.angles(20.0, 0.0))
        val both = requireNotNull(JeepInclinationEstimator.angles(JeepCalibration.GRAVITY / 2,
            JeepCalibration.GRAVITY * kotlin.math.sqrt(3.0) / 4))
        assertTrue(abs(both.pitch - 30.0) < 1e-8)
        assertTrue(abs(both.roll - 30.0) < 1e-8)
        assertNull(TimedJeepSample(analog, 1000).fresh(5000, 3500))
    }
}
