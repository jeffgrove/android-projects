package com.jeffgrove.jeepdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class InclinationMathTest {
    private val delta = 1e-8
    private fun rad(degrees: Double) = Math.toRadians(degrees)

    @Test
    fun uprightIsLevelInEachDisplayOrientation() {
        val vectors = listOf(
            SensorVector(0.0, 1.0, 0.0),
            SensorVector(1.0, 0.0, 0.0),
            SensorVector(0.0, -1.0, 0.0),
            SensorVector(-1.0, 0.0, 0.0)
        )
        vectors.forEachIndexed { rotation, v ->
            val a = requireNotNull(InclinationMath.angles(v, rotation))
            assertEquals(0.0, a.pitch, delta)
            assertEquals(0.0, a.roll, delta)
        }
    }

    @Test
    fun positiveNoseUpAndRightSideDown() {
        val pitch = rad(15.0)
        val roll = rad(20.0)
        val v = SensorVector(-sin(roll) * cos(pitch), cos(roll) * cos(pitch), -sin(pitch))
        val a = requireNotNull(InclinationMath.angles(v, 0))
        assertEquals(15.0, a.pitch, delta)
        assertEquals(20.0, a.roll, delta)
        val other = requireNotNull(InclinationMath.angles(
            SensorVector(sin(roll) * cos(pitch), cos(roll) * cos(pitch), sin(pitch)), 0
        ))
        assertEquals(-15.0, other.pitch, delta)
        assertEquals(-20.0, other.roll, delta)
    }

    @Test
    fun tiltedMountCalibrationIsIndependentOfScreenRotation() {
        val tilt = rad(30.0)
        val zero = SensorVector(0.0, cos(tilt), -sin(tilt))
        val frame = requireNotNull(InclinationMath.calibrate(zero))
        val reference = requireNotNull(InclinationMath.angles(zero, 0, frame))
        assertEquals(0.0, reference.pitch, delta)
        assertEquals(0.0, reference.roll, delta)
        val pitch = rad(12.0)
        val roll = rad(-18.0)
        val v = frame.forward * sin(pitch) +
            frame.right * (-sin(roll) * cos(pitch)) +
            frame.up * (cos(roll) * cos(pitch))
        for (rotation in 0..3) {
            val a = requireNotNull(InclinationMath.angles(v, rotation, frame))
            assertEquals(12.0, a.pitch, delta)
            assertEquals(-18.0, a.roll, delta)
        }
    }

    @Test
    fun selectsFilteredAccelerometerWhenAndroidGravityIsInvalid() {
        val zero = SensorVector(0.0, 0.0, 0.0)
        val measured = SensorVector(0.0, 9.805, 0.0)
        val hardware = SensorVector(0.0, 9.81, 0.0)
        assertEquals(measured, InclinationMath.preferredGravity(zero, measured))
        assertEquals(measured, InclinationMath.preferredGravity(null, measured))
        assertEquals(hardware, InclinationMath.preferredGravity(hardware, measured))
        assertEquals(measured, InclinationMath.preferredGravity(SensorVector(0.0, Double.NaN, 0.0), measured))
        assertEquals(measured, InclinationMath.preferredGravity(SensorVector(0.0, 90.0, 0.0), measured))
        assertNull(InclinationMath.preferredGravity(zero, null))
        assertNull(InclinationMath.preferredGravity(zero, zero))
        val angle = requireNotNull(InclinationMath.angles(
            requireNotNull(InclinationMath.preferredGravity(zero, measured)), 0
        ))
        assertEquals(0.0, angle.pitch, delta)
        assertEquals(0.0, angle.roll, delta)
    }

    @Test
    fun rejectsFlatOrInvalidCalibration() {
        assertNull(InclinationMath.calibrate(SensorVector(0.0, 0.0, 9.8)))
        assertNull(InclinationMath.calibrate(SensorVector(0.0, 0.0, 0.0)))
        assertNull(InclinationMath.angles(SensorVector(0.0, 0.0, 0.0), 0))
        assertNotNull(InclinationMath.calibrate(SensorVector(9.8, 0.0, 0.0)))
    }
}
