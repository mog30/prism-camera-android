package com.mog30.prismcamera.core.sensors.panorama

import com.mog30.prismcamera.core.sensors.gyro.GyroRingBuffer
import com.mog30.prismcamera.core.sensors.math.Quaternion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.sqrt

enum class PanoramaSweepDirection {
    UNDETERMINED,
    LEFT_TO_RIGHT,
    RIGHT_TO_LEFT,
}

data class PanoramaTrackingSnapshot(
    val isActive: Boolean = false,
    val yawDegrees: Float = 0f,
    val sweepDegrees: Float = 0f,
    val maxSweepDegrees: Float = 180f,
    val pitchOffsetDegrees: Float = 0f,
    val rollOffsetDegrees: Float = 0f,
    val direction: PanoramaSweepDirection = PanoramaSweepDirection.UNDETERMINED,
    val stepAngleDegrees: Float = 18f,
    val capturedCount: Int = 0,
    val shouldCaptureKeyFrame: Boolean = false,
    val isSweepComplete: Boolean = false,
    val isPanningTooFast: Boolean = false,
    val angularSpeedDegPerSec: Float = 0f,
) {
    val progressFraction: Float
        get() = (sweepDegrees / maxSweepDegrees.coerceAtLeast(1f)).coerceIn(0f, 1f)
}

/**
 * Unwrapped gyroscope panorama motion tracker integrating continuous `0°..360°` yaw sweep,
 * vertical horizon pitch drift, camera roll, and FOV-calibrated keyframe overlap triggers.
 */
class PanoramaMotionTracker(
    private val gyroRingBuffer: GyroRingBuffer,
) {
    private val lock = Any()

    private var active: Boolean = false
    private var maxSweepDeg: Float = 180f
    private var stepAngleDeg: Float = 18f
    private var maxFrames: Int = DEFAULT_MAX_FRAMES

    private var lastOrientation: Quaternion? = null
    private var lastTimestampNs: Long = -1L
    private var cumulativeYawDeg: Float = 0f
    private var cumulativePitchDeg: Float = 0f
    private var cumulativeRollDeg: Float = 0f
    private var direction: PanoramaSweepDirection = PanoramaSweepDirection.UNDETERMINED
    private var lastCapturedSweepDeg: Float = -1000f
    private var capturedCount: Int = 0
    private var latestSnapshot: PanoramaTrackingSnapshot = PanoramaTrackingSnapshot()

    fun start(
        maxSweepDegrees: Float,
        horizontalFovDegrees: Float,
        overlapFraction: Float = DEFAULT_OVERLAP_FRACTION,
        startTimestampNs: Long = -1L,
        initialOrientation: Quaternion? = null,
    ): PanoramaTrackingSnapshot = synchronized(lock) {
        active = true
        maxSweepDeg = maxSweepDegrees.coerceIn(60f, 360f)
        stepAngleDeg = computeStepAngleDegrees(horizontalFovDegrees, overlapFraction)
        maxFrames = ((maxSweepDeg / stepAngleDeg).toInt() + 3).coerceIn(6, MAX_KEYFRAMES_HARD_CAP)

        lastOrientation = initialOrientation
            ?: if (startTimestampNs > 0L) gyroRingBuffer.sampleOrientationAt(startTimestampNs) else null
        lastTimestampNs = startTimestampNs
        cumulativeYawDeg = 0f
        cumulativePitchDeg = 0f
        cumulativeRollDeg = 0f
        direction = PanoramaSweepDirection.UNDETERMINED
        lastCapturedSweepDeg = -1000f
        capturedCount = 0

        val snap = PanoramaTrackingSnapshot(
            isActive = true,
            maxSweepDegrees = maxSweepDeg,
            stepAngleDegrees = stepAngleDeg,
            capturedCount = 0,
            shouldCaptureKeyFrame = true, // Always capture anchor keyframe at 0° immediately.
        )
        latestSnapshot = snap
        snap
    }

    /**
     * Advances tracker state by sampling [GyroRingBuffer] at [timestampNs].
     */
    fun updateFromGyroAt(timestampNs: Long): PanoramaTrackingSnapshot {
        val orientation = gyroRingBuffer.sampleOrientationAt(timestampNs)
        return synchronized(lock) {
            if (!active) return@synchronized latestSnapshot
            if (orientation == null) return@synchronized latestSnapshot
            updateWithOrientationLocked(orientation, timestampNs)
        }
    }

    /**
     * Pure deterministic update overload accepting a direct orientation quaternion (ideal for unit tests).
     */
    fun updateWithOrientation(
        orientation: Quaternion,
        timestampNs: Long,
    ): PanoramaTrackingSnapshot = synchronized(lock) {
        if (!active) return@synchronized latestSnapshot
        updateWithOrientationLocked(orientation, timestampNs)
    }

    fun markKeyFrameCaptured(atSweepDegrees: Float = latestSnapshot.sweepDegrees) {
        synchronized(lock) {
            if (!active) return
            capturedCount++
            lastCapturedSweepDeg = atSweepDegrees
            latestSnapshot = latestSnapshot.copy(
                capturedCount = capturedCount,
                shouldCaptureKeyFrame = false,
                isSweepComplete = latestSnapshot.sweepDegrees >= (maxSweepDeg - COMPLETE_TOLERANCE_DEG) ||
                    capturedCount >= maxFrames,
            )
        }
    }

    fun stop(): PanoramaTrackingSnapshot = synchronized(lock) {
        active = false
        val finalSnap = latestSnapshot.copy(isActive = false, shouldCaptureKeyFrame = false)
        latestSnapshot = finalSnap
        finalSnap
    }

    fun currentSnapshot(): PanoramaTrackingSnapshot = synchronized(lock) { latestSnapshot }

    private fun updateWithOrientationLocked(
        orientation: Quaternion,
        timestampNs: Long,
    ): PanoramaTrackingSnapshot {
        val prev = lastOrientation
        var angularSpeedDegSec = 0f

        if (prev != null) {
            var qDelta = (prev.conjugate() * orientation).normalized()
            if (qDelta.w < 0f) {
                qDelta = Quaternion(-qDelta.w, -qDelta.x, -qDelta.y, -qDelta.z)
            }
            val sinHalf = sqrt(
                qDelta.x * qDelta.x + qDelta.y * qDelta.y + qDelta.z * qDelta.z,
            )
            if (sinHalf > 1e-6f) {
                val angleRad = 2f * atan2(sinHalf, qDelta.w)
                val scaleDeg = (angleRad / sinHalf) * RAD_TO_DEG
                val dPitchDeg = qDelta.x * scaleDeg
                val dYawDeg = qDelta.y * scaleDeg
                val dRollDeg = qDelta.z * scaleDeg

                cumulativePitchDeg += dPitchDeg
                cumulativeYawDeg += dYawDeg
                cumulativeRollDeg += dRollDeg

                if (lastTimestampNs >= 0L && timestampNs > lastTimestampNs) {
                    val dtSec = (timestampNs - lastTimestampNs) * 1e-9f
                    if (dtSec > 1e-4f) {
                        angularSpeedDegSec = abs(dYawDeg) / dtSec
                    }
                }
            }
        }

        lastOrientation = orientation
        lastTimestampNs = timestampNs

        if (direction == PanoramaSweepDirection.UNDETERMINED &&
            abs(cumulativeYawDeg) >= DIRECTION_LOCK_THRESHOLD_DEG
        ) {
            direction = if (cumulativeYawDeg >= 0f) {
                PanoramaSweepDirection.LEFT_TO_RIGHT
            } else {
                PanoramaSweepDirection.RIGHT_TO_LEFT
            }
        }

        val directedSweepDeg = when (direction) {
            PanoramaSweepDirection.LEFT_TO_RIGHT -> cumulativeYawDeg.coerceAtLeast(0f)
            PanoramaSweepDirection.RIGHT_TO_LEFT -> (-cumulativeYawDeg).coerceAtLeast(0f)
            PanoramaSweepDirection.UNDETERMINED -> abs(cumulativeYawDeg)
        }

        val isComplete = directedSweepDeg >= (maxSweepDeg - COMPLETE_TOLERANCE_DEG) ||
            capturedCount >= maxFrames
        val shouldCapture = capturedCount == 0 ||
            (!isComplete && (directedSweepDeg - lastCapturedSweepDeg) >= stepAngleDeg)

        val snap = PanoramaTrackingSnapshot(
            isActive = true,
            yawDegrees = cumulativeYawDeg,
            sweepDegrees = directedSweepDeg,
            maxSweepDegrees = maxSweepDeg,
            pitchOffsetDegrees = cumulativePitchDeg,
            rollOffsetDegrees = cumulativeRollDeg,
            direction = direction,
            stepAngleDegrees = stepAngleDeg,
            capturedCount = capturedCount,
            shouldCaptureKeyFrame = shouldCapture,
            isSweepComplete = isComplete,
            isPanningTooFast = angularSpeedDegSec > MAX_COMFORTABLE_PAN_SPEED_DEG_S,
            angularSpeedDegPerSec = angularSpeedDegSec,
        )
        latestSnapshot = snap
        return snap
    }

    companion object {
        const val DEFAULT_OVERLAP_FRACTION = 0.70f
        const val MIN_STEP_ANGLE_DEG = 8f
        const val MAX_STEP_ANGLE_DEG = 28f
        private const val DIRECTION_LOCK_THRESHOLD_DEG = 3.5f
        private const val COMPLETE_TOLERANCE_DEG = 2.0f
        private const val MAX_COMFORTABLE_PAN_SPEED_DEG_S = 55f
        private const val DEFAULT_MAX_FRAMES = 28
        private const val MAX_KEYFRAMES_HARD_CAP = 36
        private const val RAD_TO_DEG = (180.0 / PI).toFloat()

        /**
         * Computes horizontal or vertical pinhole field of view in degrees from normalized focal
         * length (`focalPixels / sensorPixels`).
         */
        fun computeFovDegrees(focalNorm: Float): Float {
            val safeFocal = focalNorm.coerceIn(0.2f, 10f)
            return (2.0 * atan(0.5 / safeFocal.toDouble()) * (180.0 / PI)).toFloat()
        }

        /**
         * Computes the angular sweep interval between consecutive panorama keyframes to maintain
         * the desired [overlapFraction] (default 70% overlap -> 30% step).
         */
        fun computeStepAngleDegrees(
            horizontalFovDegrees: Float,
            overlapFraction: Float = DEFAULT_OVERLAP_FRACTION,
        ): Float {
            val safeOverlap = overlapFraction.coerceIn(0.40f, 0.85f)
            val rawStep = horizontalFovDegrees.coerceIn(20f, 120f) * (1f - safeOverlap)
            return rawStep.coerceIn(MIN_STEP_ANGLE_DEG, MAX_STEP_ANGLE_DEG)
        }
    }
}
