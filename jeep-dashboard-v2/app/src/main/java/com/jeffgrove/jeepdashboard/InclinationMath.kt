package com.jeffgrove.jeepdashboard

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/** Vector in the device's natural sensor coordinate system unless noted. */
data class SensorVector(val x: Double, val y: Double, val z: Double) {
    fun dot(v: SensorVector): Double = x * v.x + y * v.y + z * v.z
    fun cross(v: SensorVector) = SensorVector(
        y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x
    )
    fun length(): Double = sqrt(dot(this))
    operator fun times(k: Double) = SensorVector(x * k, y * k, z * k)
    operator fun plus(v: SensorVector) = SensorVector(x + v.x, y + v.y, z + v.z)
    operator fun minus(v: SensorVector) = SensorVector(x - v.x, y - v.y, z - v.z)
    fun unit(): SensorVector? {
        val n = length()
        return if (n.isFinite() && n > 1e-6) this * (1.0 / n) else null
    }
}

data class MountFrame(val forward: SensorVector, val right: SensorVector, val up: SensorVector)
data class Inclination(val pitch: Double, val roll: Double)

object InclinationMath {
    private val screenForward = SensorVector(0.0, 0.0, -1.0)

    /**
     * Gravity should be near 1 g. Reject zero, nonfinite, and implausible
     * vectors rather than using them to calculate an inclination.
     * The wide range allows modest dynamic acceleration during slow travel.
     */
    fun usableGravity(v: SensorVector?): SensorVector? =
        v?.takeIf { it.length() in 7.0..12.0 }

    fun preferredGravity(androidGravity: SensorVector?, filteredAcceleration: SensorVector?): SensorVector? =
        usableGravity(androidGravity) ?: usableGravity(filteredAcceleration)

    /** Surface rotation is 0, 1, 2, or 3 (quarter turns from natural orientation). */
    fun toScreen(v: SensorVector, rotation: Int): SensorVector = when (rotation) {
        1 -> SensorVector(-v.y, v.x, v.z)
        2 -> SensorVector(-v.x, -v.y, v.z)
        3 -> SensorVector(v.y, -v.x, v.z)
        else -> v
    }

    /**
     * At zero, gravity establishes vehicle up. Project the screen's inward
     * normal onto the horizontal plane for vehicle forward. The mount must
     * face straight back, not be yawed toward one side of the cabin.
     * A nearly horizontal screen cannot establish that forward direction.
     */
    fun calibrate(gravity: SensorVector): MountFrame? {
        val up = gravity.unit() ?: return null
        val projected = screenForward - up * screenForward.dot(up)
        if (projected.length() < 0.25) return null
        val forward = projected.unit() ?: return null
        val right = forward.cross(up).unit() ?: return null
        return MountFrame(forward, right, up)
    }

    /**
     * Positive pitch = nose up; positive roll = right side down.
     * Without a calibration, assume display upright, facing rearward.
     * Calibration is tied to physical device axes, NOT the rotating UI.
     */
    fun angles(gravity: SensorVector, rotation: Int, mount: MountFrame? = null): Inclination? {
        val g = gravity.unit() ?: return null
        val f: Double
        val r: Double
        val u: Double
        if (mount == null) {
            val screen = toScreen(g, rotation)
            f = -screen.z
            r = screen.x
            u = screen.y
        } else {
            f = g.dot(mount.forward)
            r = g.dot(mount.right)
            u = g.dot(mount.up)
        }
        val transverse = hypot(r, u)
        // Roll is undefined when the nose is nearly vertical.
        if (transverse < 1e-6) return Inclination(Math.toDegrees(atan2(f, transverse)), Double.NaN)
        return Inclination(
            Math.toDegrees(atan2(f, transverse)),
            Math.toDegrees(atan2(-r, u))
        )
    }
}
