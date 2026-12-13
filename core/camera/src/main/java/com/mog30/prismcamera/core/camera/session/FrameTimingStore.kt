package com.mog30.prismcamera.core.camera.session

import com.mog30.prismcamera.core.camera.capability.TimestampSource
import kotlin.math.abs

/**
 * Per-frame hardware timing metadata captured from Camera2 [android.hardware.camera2.TotalCaptureResult]
 * and matched against `SurfaceTexture.getTimestamp()` by the OpenGL Super-Steady renderer.
 */
data class FrameTimingMetadata(
    val sensorTimestampNs: Long,
    val alignedSensorTimestampNs: Long,
    val exposureTimeNs: Long,
    val rollingShutterSkewNs: Long,
    val zoomRatio: Float,
    val activePhysicalCameraId: String?,
)

/**
 * Thread-safe bounded ring store mapping Camera2 `SENSOR_TIMESTAMP` values to per-frame exposure
 * and rolling-shutter readout durations, aligning monotonic clocks to `CLOCK_BOOTTIME` when needed.
 */
class FrameTimingStore(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity >= 8) { "FrameTimingStore capacity must be >= 8" }
    }

    private val lock = Any()
    private val entries = arrayOfNulls<FrameTimingMetadata>(capacity)
    private var nextWriteIndex = 0
    private var count = 0

    val size: Int
        get() = synchronized(lock) { count }

    fun clear() {
        synchronized(lock) {
            entries.fill(null)
            nextWriteIndex = 0
            count = 0
        }
    }

    fun record(
        sensorTimestampNs: Long,
        timestampSource: TimestampSource,
        clockOffsetToRealtimeNs: Long,
        exposureTimeNs: Long,
        rollingShutterSkewNs: Long,
        zoomRatio: Float,
        activePhysicalCameraId: String?,
    ) {
        if (sensorTimestampNs <= 0L) return
        val alignedTs = when (timestampSource) {
            TimestampSource.REALTIME -> sensorTimestampNs
            TimestampSource.UNKNOWN -> sensorTimestampNs + clockOffsetToRealtimeNs
        }
        val entry = FrameTimingMetadata(
            sensorTimestampNs = sensorTimestampNs,
            alignedSensorTimestampNs = alignedTs,
            exposureTimeNs = exposureTimeNs.coerceAtLeast(0L),
            rollingShutterSkewNs = rollingShutterSkewNs.coerceAtLeast(0L),
            zoomRatio = zoomRatio,
            activePhysicalCameraId = activePhysicalCameraId,
        )
        synchronized(lock) {
            entries[nextWriteIndex] = entry
            nextWriteIndex = (nextWriteIndex + 1) % capacity
            if (count < capacity) count++
        }
    }

    /**
     * Finds the [FrameTimingMetadata] matching [surfaceTimestampNs] (`SurfaceTexture.getTimestamp()`):
     * 1. Exact `sensorTimestampNs` match.
     * 2. Nearest timestamp within [toleranceNs] (default 2ms for minor HAL jitter).
     * 3. Latest recorded metadata fallback so GL rendering never stalls on missing metadata.
     */
    fun findForSurfaceTimestamp(
        surfaceTimestampNs: Long,
        toleranceNs: Long = DEFAULT_MATCH_TOLERANCE_NS,
    ): FrameTimingMetadata? = synchronized(lock) {
        if (count == 0) return null

        var bestMatch: FrameTimingMetadata? = null
        var bestDiff = Long.MAX_VALUE

        for (i in 0 until count) {
            val idx = (nextWriteIndex - 1 - i + capacity) % capacity
            val candidate = entries[idx] ?: continue
            val diff = abs(candidate.sensorTimestampNs - surfaceTimestampNs)
            if (diff == 0L) {
                return candidate
            }
            if (diff < bestDiff) {
                bestDiff = diff
                bestMatch = candidate
            }
        }

        if (bestMatch != null && bestDiff <= toleranceNs) {
            bestMatch
        } else {
            entries[(nextWriteIndex - 1 + capacity) % capacity]
        }
    }

    fun latest(): FrameTimingMetadata? = synchronized(lock) {
        if (count == 0) return null
        entries[(nextWriteIndex - 1 + capacity) % capacity]
    }

    companion object {
        const val DEFAULT_CAPACITY = 64
        const val DEFAULT_MATCH_TOLERANCE_NS = 2_000_000L // 2ms
    }
}
