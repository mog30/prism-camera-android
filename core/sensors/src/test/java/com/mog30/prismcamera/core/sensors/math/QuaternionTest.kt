package com.mog30.prismcamera.core.sensors.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class QuaternionTest {

    @Test
    fun fromAxisAngle_andRotateVector_matchesRotationMatrix3x3() {
        val q = Quaternion.fromAxisAngle(0.3f, 0.7f, -0.5f, 0.85f)
        val vx = 1.2f
        val vy = -0.4f
        val vz = 0.9f

        val (rx, ry, rz) = q.rotateVector(vx, vy, vz)
        val m = q.toRotationMatrix3x3()
        val mx = m[0] * vx + m[1] * vy + m[2] * vz
        val my = m[3] * vx + m[4] * vy + m[5] * vz
        val mz = m[6] * vx + m[7] * vy + m[8] * vz

        assertEquals(mx, rx, 1e-5f)
        assertEquals(my, ry, 1e-5f)
        assertEquals(mz, rz, 1e-5f)
    }

    @Test
    fun fromAngularVelocity_integratesQuarterTurnAroundZ() {
        val q = Quaternion.fromAngularVelocity(0f, 0f, (PI / 2.0).toFloat(), 1.0f)
        val (rx, ry, rz) = q.rotateVector(1f, 0f, 0f)
        assertEquals(0f, rx, 1e-5f)
        assertEquals(1f, ry, 1e-5f)
        assertEquals(0f, rz, 1e-5f)
    }

    @Test
    fun slerp_handlesShortestPathAndAntipodalNegation() {
        val q0 = Quaternion.IDENTITY
        val q1 = Quaternion.fromAxisAngle(0f, 0f, 1f, 0.8f)
        val negQ1 = Quaternion(-q1.w, -q1.x, -q1.y, -q1.z)

        val midPos = Quaternion.slerp(q0, q1, 0.5f)
        val midNeg = Quaternion.slerp(q0, negQ1, 0.5f)

        assertEquals(0.4f, midPos.rotationAngleRad(), 1e-4f)
        assertTrue(midPos.angleTo(midNeg) < 1e-4f)
    }

    @Test
    fun clampAngle_capsLargeRotationWhilePreservingAxis() {
        val large = Quaternion.fromAxisAngle(0f, 1f, 0f, 0.6f)
        val clamped = Quaternion.clampAngle(large, 0.15f)
        assertEquals(0.15f, clamped.rotationAngleRad(), 1e-4f)
        assertEquals(0f, clamped.x, 1e-5f)
        assertTrue(clamped.y > 0f)
        assertEquals(0f, clamped.z, 1e-5f)
    }
}
