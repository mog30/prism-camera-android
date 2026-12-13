package com.mog30.prismcamera.core.sensors.gyro

import com.mog30.prismcamera.core.sensors.math.Quaternion

/**
 * Allocation-free ring buffer storing time-stamped integrated gyroscope orientations and angular
 * velocities for hardware-synchronized querying at exact Camera2 `SENSOR_TIMESTAMP` instants
 * (including per-row rolling shutter timestamps).
 */
class GyroRingBuffer(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity >= 8) { "GyroRingBuffer capacity must be >= 8" }
    }

    private val lock = Any()
    private val timestampsNs = LongArray(capacity)
    private val qw = FloatArray(capacity)
    private val qx = FloatArray(capacity)
    private val qy = FloatArray(capacity)
    private val qz = FloatArray(capacity)
    private val omegaX = FloatArray(capacity)
    private val omegaY = FloatArray(capacity)
    private val omegaZ = FloatArray(capacity)

    private var head = 0
    private var count = 0

    val size: Int
        get() = synchronized(lock) { count }

    fun clear() {
        synchronized(lock) {
            head = 0
            count = 0
        }
    }

    /**
     * Integrates a new gyroscope angular-velocity sample `(wx, wy, wz)` (rad/s in camera sensor
     * coordinates) at [timestampNs].
     */
    fun pushGyroSample(
        timestampNs: Long,
        wx: Float,
        wy: Float,
        wz: Float,
    ) {
        synchronized(lock) {
            if (count == 0) {
                writeSlotLocked(0, timestampNs, Quaternion.IDENTITY, wx, wy, wz)
                head = 0
                count = 1
                return
            }

            val lastIdx = logicalIndexLocked(count - 1)
            val prevTimestampNs = timestampsNs[lastIdx]
            val dtNs = timestampNs - prevTimestampNs
            if (dtNs <= 0L) return

            val nextOrientation = if (dtNs > MAX_INTEGRATION_GAP_NS) {
                Quaternion.IDENTITY
            } else {
                val prevQ = readQuaternionLocked(lastIdx)
                // Trapezoidal angular velocity average reduces phase lag at 200-400Hz.
                val avgWx = 0.5f * (omegaX[lastIdx] + wx)
                val avgWy = 0.5f * (omegaY[lastIdx] + wy)
                val avgWz = 0.5f * (omegaZ[lastIdx] + wz)
                val dtSec = dtNs * NANOS_TO_SECONDS
                val delta = Quaternion.fromAngularVelocity(avgWx, avgWy, avgWz, dtSec)
                (prevQ * delta).normalized()
            }

            val insertIdx = if (count < capacity) {
                val idx = (head + count) % capacity
                count++
                idx
            } else {
                val idx = head
                head = (head + 1) % capacity
                idx
            }

            writeSlotLocked(insertIdx, timestampNs, nextOrientation, wx, wy, wz)
        }
    }

    /**
     * Queries the interpolated orientation quaternion at exact [timestampNs] using binary search
     * + shortest-arc SLERP. Extrapolates up to [MAX_EXTRAPOLATION_NS] ahead of the newest sample
     * using the latest angular velocity so rolling-shutter bottom rows never stall.
     */
    fun sampleOrientationAt(timestampNs: Long): Quaternion? {
        synchronized(lock) {
            if (count == 0) return null
            if (count == 1) {
                return extrapolateFromIndexLocked(logicalIndexLocked(0), timestampNs)
            }

            val firstIdx = logicalIndexLocked(0)
            if (timestampNs <= timestampsNs[firstIdx]) {
                return readQuaternionLocked(firstIdx)
            }

            val lastIdx = logicalIndexLocked(count - 1)
            if (timestampNs >= timestampsNs[lastIdx]) {
                return extrapolateFromIndexLocked(lastIdx, timestampNs)
            }

            // Binary search for largest logical index `lo` with timestampsNs[lo] <= timestampNs.
            var lo = 0
            var hi = count - 1
            while (lo + 1 < hi) {
                val mid = (lo + hi) ushr 1
                val midTs = timestampsNs[logicalIndexLocked(mid)]
                if (midTs <= timestampNs) {
                    lo = mid
                } else {
                    hi = mid
                }
            }

            val idx0 = logicalIndexLocked(lo)
            val idx1 = logicalIndexLocked(hi)
            val t0 = timestampsNs[idx0]
            val t1 = timestampsNs[idx1]
            val span = t1 - t0
            if (span <= 0L) return readQuaternionLocked(idx0)

            val fraction = ((timestampNs - t0).toDouble() / span.toDouble()).toFloat()
            return Quaternion.slerp(
                readQuaternionLocked(idx0),
                readQuaternionLocked(idx1),
                fraction,
            )
        }
    }

    /**
     * Returns the relative rotation from [fromTimestampNs] to [toTimestampNs]:
     * `q(from)^-1 * q(to)`.
     */
    fun sampleDeltaRotation(
        fromTimestampNs: Long,
        toTimestampNs: Long,
    ): Quaternion {
        val qFrom = sampleOrientationAt(fromTimestampNs) ?: return Quaternion.IDENTITY
        val qTo = sampleOrientationAt(toTimestampNs) ?: return Quaternion.IDENTITY
        return (qFrom.conjugate() * qTo).normalized()
    }

    private fun extrapolateFromIndexLocked(idx: Int, targetTimestampNs: Long): Quaternion {
        val baseQ = readQuaternionLocked(idx)
        val dtNs = (targetTimestampNs - timestampsNs[idx]).coerceIn(0L, MAX_EXTRAPOLATION_NS)
        if (dtNs == 0L) return baseQ
        val delta = Quaternion.fromAngularVelocity(
            wx = omegaX[idx],
            wy = omegaY[idx],
            wz = omegaZ[idx],
            dtSeconds = dtNs * NANOS_TO_SECONDS,
        )
        return (baseQ * delta).normalized()
    }

    private fun logicalIndexLocked(logicalOffset: Int): Int =
        (head + logicalOffset) % capacity

    private fun readQuaternionLocked(idx: Int): Quaternion =
        Quaternion(qw[idx], qx[idx], qy[idx], qz[idx])

    private fun writeSlotLocked(
        idx: Int,
        timestampNs: Long,
        q: Quaternion,
        wx: Float,
        wy: Float,
        wz: Float,
    ) {
        timestampsNs[idx] = timestampNs
        qw[idx] = q.w
        qx[idx] = q.x
        qy[idx] = q.y
        qz[idx] = q.z
        omegaX[idx] = wx
        omegaY[idx] = wy
        omegaZ[idx] = wz
    }

    companion object {
        const val DEFAULT_CAPACITY = 1024
        private const val NANOS_TO_SECONDS = 1e-9f
        private const val MAX_INTEGRATION_GAP_NS = 200_000_000L // 200ms
        private const val MAX_EXTRAPOLATION_NS = 15_000_000L // 15ms
    }
}
