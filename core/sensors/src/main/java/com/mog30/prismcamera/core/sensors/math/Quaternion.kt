package com.mog30.prismcamera.core.sensors.math

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit quaternion `(w, x, y, z)` representing 3D orientation / rotation in right-handed space.
 * All angular operations are in radians.
 */
data class Quaternion(
    val w: Float,
    val x: Float,
    val y: Float,
    val z: Float,
) {
    fun normalized(): Quaternion {
        val normSq = w.toDouble() * w + x.toDouble() * x + y.toDouble() * y + z.toDouble() * z
        if (normSq <= EPSILON_SQ) return IDENTITY
        val invNorm = (1.0 / sqrt(normSq)).toFloat()
        return Quaternion(w * invNorm, x * invNorm, y * invNorm, z * invNorm)
    }

    fun conjugate(): Quaternion = Quaternion(w, -x, -y, -z)

    operator fun times(other: Quaternion): Quaternion = Quaternion(
        w = w * other.w - x * other.x - y * other.y - z * other.z,
        x = w * other.x + x * other.w + y * other.z - z * other.y,
        y = w * other.y - x * other.z + y * other.w + z * other.x,
        z = w * other.z + x * other.y - y * other.x + z * other.w,
    )

    fun dot(other: Quaternion): Float =
        w * other.w + x * other.x + y * other.y + z * other.z

    /**
     * Geodesic rotation angle represented by this quaternion in `[0, PI]` radians.
     */
    fun rotationAngleRad(): Float {
        val clampedW = abs(normalized().w.toDouble()).coerceIn(0.0, 1.0)
        return (2.0 * acos(clampedW)).toFloat()
    }

    /**
     * Shortest angular distance in radians between `this` and [other].
     */
    fun angleTo(other: Quaternion): Float {
        val d = abs(normalized().dot(other.normalized()).toDouble()).coerceIn(0.0, 1.0)
        return (2.0 * acos(d)).toFloat()
    }

    /**
     * Rotates 3D vector `(vx, vy, vz)` by this unit quaternion (`q * v * q*`).
     */
    fun rotateVector(vx: Float, vy: Float, vz: Float): Triple<Float, Float, Float> {
        val q = normalized()
        val tx = 2f * (q.y * vz - q.z * vy)
        val ty = 2f * (q.z * vx - q.x * vz)
        val tz = 2f * (q.x * vy - q.y * vx)
        return Triple(
            vx + q.w * tx + (q.y * tz - q.z * ty),
            vy + q.w * ty + (q.z * tx - q.x * tz),
            vz + q.w * tz + (q.x * ty - q.y * tx),
        )
    }

    /**
     * Converts to a row-major 3x3 rotation matrix `FloatArray(9)`.
     */
    fun toRotationMatrix3x3(): FloatArray {
        val q = normalized()
        val xx = q.x * q.x
        val yy = q.y * q.y
        val zz = q.z * q.z
        val xy = q.x * q.y
        val xz = q.x * q.z
        val yz = q.y * q.z
        val wx = q.w * q.x
        val wy = q.w * q.y
        val wz = q.w * q.z

        return floatArrayOf(
            1f - 2f * (yy + zz), 2f * (xy - wz), 2f * (xz + wy),
            2f * (xy + wz), 1f - 2f * (xx + zz), 2f * (yz - wx),
            2f * (xz - wy), 2f * (yz + wx), 1f - 2f * (xx + yy),
        )
    }

    /**
     * Converts to a column-major 4x4 rotation matrix `FloatArray(16)` for OpenGL ES uniforms.
     */
    fun toRotationMatrix4x4(): FloatArray {
        val r = toRotationMatrix3x3()
        return floatArrayOf(
            r[0], r[3], r[6], 0f,
            r[1], r[4], r[7], 0f,
            r[2], r[5], r[8], 0f,
            0f, 0f, 0f, 1f,
        )
    }

    companion object {
        val IDENTITY = Quaternion(1f, 0f, 0f, 0f)
        private const val EPSILON_SQ = 1e-12
        private const val SLERP_DOT_THRESHOLD = 0.9995

        fun fromAxisAngle(
            axisX: Float,
            axisY: Float,
            axisZ: Float,
            angleRad: Float,
        ): Quaternion {
            val normSq = axisX.toDouble() * axisX + axisY.toDouble() * axisY + axisZ.toDouble() * axisZ
            if (normSq <= EPSILON_SQ || abs(angleRad) < 1e-7f) return IDENTITY
            val invNorm = 1.0 / sqrt(normSq)
            val halfAngle = angleRad.toDouble() * 0.5
            val sinHalf = sin(halfAngle)
            val cosHalf = cos(halfAngle)
            return Quaternion(
                w = cosHalf.toFloat(),
                x = (axisX * invNorm * sinHalf).toFloat(),
                y = (axisY * invNorm * sinHalf).toFloat(),
                z = (axisZ * invNorm * sinHalf).toFloat(),
            )
        }

        /**
         * Exact exponential-map integration of angular velocity `(wx, wy, wz)` (rad/s) over [dtSeconds].
         */
        fun fromAngularVelocity(
            wx: Float,
            wy: Float,
            wz: Float,
            dtSeconds: Float,
        ): Quaternion {
            if (dtSeconds <= 0f) return IDENTITY
            val dx = wx.toDouble() * dtSeconds
            val dy = wy.toDouble() * dtSeconds
            val dz = wz.toDouble() * dtSeconds
            val angle = sqrt(dx * dx + dy * dy + dz * dz)
            if (angle < 1e-6) {
                return Quaternion(
                    w = 1f,
                    x = (dx * 0.5).toFloat(),
                    y = (dy * 0.5).toFloat(),
                    z = (dz * 0.5).toFloat(),
                ).normalized()
            }
            val halfAngle = angle * 0.5
            val scale = sin(halfAngle) / angle
            return Quaternion(
                w = cos(halfAngle).toFloat(),
                x = (dx * scale).toFloat(),
                y = (dy * scale).toFloat(),
                z = (dz * scale).toFloat(),
            )
        }

        /**
         * Shortest-arc spherical linear interpolation between unit quaternions [from] and [to].
         */
        fun slerp(from: Quaternion, to: Quaternion, t: Float): Quaternion {
            val alpha = t.coerceIn(0f, 1f).toDouble()
            val q0 = from.normalized()
            var q1 = to.normalized()
            var dot = q0.dot(q1).toDouble()

            if (dot < 0.0) {
                q1 = Quaternion(-q1.w, -q1.x, -q1.y, -q1.z)
                dot = -dot
            }
            dot = dot.coerceIn(0.0, 1.0)

            if (dot > SLERP_DOT_THRESHOLD) {
                return Quaternion(
                    w = (q0.w + alpha * (q1.w - q0.w)).toFloat(),
                    x = (q0.x + alpha * (q1.x - q0.x)).toFloat(),
                    y = (q0.y + alpha * (q1.y - q0.y)).toFloat(),
                    z = (q0.z + alpha * (q1.z - q0.z)).toFloat(),
                ).normalized()
            }

            val theta0 = acos(dot)
            val sinTheta0 = sin(theta0)
            val theta = theta0 * alpha
            val s0 = cos(theta) - dot * sin(theta) / sinTheta0
            val s1 = sin(theta) / sinTheta0

            return Quaternion(
                w = (s0 * q0.w + s1 * q1.w).toFloat(),
                x = (s0 * q0.x + s1 * q1.x).toFloat(),
                y = (s0 * q0.y + s1 * q1.y).toFloat(),
                z = (s0 * q0.z + s1 * q1.z).toFloat(),
            ).normalized()
        }

        /**
         * Clamps the rotation angle of [delta] to at most [maxAngleRad] while preserving its axis.
         */
        fun clampAngle(delta: Quaternion, maxAngleRad: Float): Quaternion {
            if (maxAngleRad <= 0f) return IDENTITY
            val q = delta.normalized()
            val positive = if (q.w < 0f) Quaternion(-q.w, -q.x, -q.y, -q.z) else q
            val angle = positive.rotationAngleRad()
            if (angle <= maxAngleRad || angle < 1e-6f) return positive
            val fraction = (maxAngleRad / angle).coerceIn(0f, 1f)
            return slerp(IDENTITY, positive, fraction)
        }
    }
}
