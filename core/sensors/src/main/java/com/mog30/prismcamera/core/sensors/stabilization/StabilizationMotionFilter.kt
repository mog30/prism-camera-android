package com.mog30.prismcamera.core.sensors.stabilization

import com.mog30.prismcamera.core.sensors.gyro.GyroRingBuffer
import com.mog30.prismcamera.core.sensors.math.Quaternion
import kotlin.math.exp
import kotlin.math.sqrt

data class StabilizationConfig(
    val smoothingTimeConstantSec: Float = 0.24f,
    val defaultMaxCorrectionAngleRad: Float = 0.14f,
    val cropMarginFraction: Float = 0.14f,
    val rollingShutterSlices: Int = 16,
) {
    init {
        require(smoothingTimeConstantSec > 0f) { "smoothingTimeConstantSec must be positive" }
        require(rollingShutterSlices >= 1) { "rollingShutterSlices must be >= 1" }
    }
}

/**
 * Per-frame stabilization solution computed for a single Camera2 frame timestamp and rolling-shutter
 * readout window.
 *
 * [rowCorrections] contains `slices + 1` unit quaternions sampled evenly from top sensor row (`0.0`)
 * to bottom sensor row (`1.0`). Each quaternion `q_i = q_virtual^-1 * q_actual(t_row_i)` maps a ray
 * in the actual camera frame into the smoothed virtual gimbal frame.
 */
data class FrameStabilizationResult(
    val frameTimestampNs: Long,
    val centerCorrection: Quaternion,
    val rowCorrections: List<Quaternion>,
    val appliedMaxAngleRad: Float,
)

/**
 * Framerate-independent virtual-gimbal trajectory filter with boundary-aware crop clamping and
 * per-row rolling-shutter motion sampling.
 */
class StabilizationMotionFilter(
    private val gyroRingBuffer: GyroRingBuffer,
    private val config: StabilizationConfig = StabilizationConfig(),
) {
    private val lock = Any()
    private var smoothedOrientation: Quaternion? = null
    private var lastCenterTimestampNs: Long = 0L

    @Volatile
    private var smoothingTimeConstantOverrideSec: Float? = null

    fun setSmoothingTimeConstantOverride(tauSeconds: Float?) {
        smoothingTimeConstantOverrideSec = tauSeconds?.coerceIn(0.05f, MAX_HYPERLAPSE_TAU_SEC)
    }

    fun reset() {
        synchronized(lock) {
            smoothedOrientation = null
            lastCenterTimestampNs = 0L
        }
    }

    /**
     * Computes stabilized per-row correction quaternions for a frame whose first row started
     * exposing at [frameStartTimestampNs], with [exposureTimeNs] exposure duration and
     * [rollingShutterSkewNs] top-to-bottom sensor readout skew.
     */
    fun computeFrameStabilization(
        frameStartTimestampNs: Long,
        exposureTimeNs: Long,
        rollingShutterSkewNs: Long,
        maxCorrectionAngleRad: Float = config.defaultMaxCorrectionAngleRad,
    ): FrameStabilizationResult? = synchronized(lock) {
        val safeExposureNs = exposureTimeNs.coerceAtLeast(0L)
        val safeSkewNs = rollingShutterSkewNs.coerceAtLeast(0L)
        val safeMaxAngle = maxCorrectionAngleRad.coerceAtLeast(0.01f)

        val midExposureOffsetNs = safeExposureNs / 2L
        val centerTimestampNs = frameStartTimestampNs + midExposureOffsetNs + safeSkewNs / 2L
        val actualCenter = gyroRingBuffer.sampleOrientationAt(centerTimestampNs) ?: return null

        val prevSmoothed = smoothedOrientation
        val nextSmoothed = if (prevSmoothed == null || lastCenterTimestampNs <= 0L) {
            actualCenter
        } else {
            val dtNs = centerTimestampNs - lastCenterTimestampNs
            if (dtNs <= 0L || dtNs > MAX_FRAME_GAP_NS) {
                actualCenter
            } else {
                val dtSec = dtNs * NANOS_TO_SECONDS
                val activeTau = (smoothingTimeConstantOverrideSec ?: config.smoothingTimeConstantSec)
                    .toDouble()
                val alpha = (1.0 - exp(-dtSec.toDouble() / activeTau))
                    .toFloat()
                    .coerceIn(0.01f, 1f)
                val candidate = Quaternion.slerp(prevSmoothed, actualCenter, alpha)

                // Boundary-aware clamping: if the virtual camera lags beyond the crop budget
                // (e.g., during an intentional fast pan), smoothly drag it to the crop boundary.
                val residual = (candidate.conjugate() * actualCenter).normalized()
                if (residual.rotationAngleRad() > safeMaxAngle) {
                    val clampedResidual = Quaternion.clampAngle(residual, safeMaxAngle)
                    (actualCenter * clampedResidual.conjugate()).normalized()
                } else {
                    candidate
                }
            }
        }

        smoothedOrientation = nextSmoothed
        lastCenterTimestampNs = centerTimestampNs

        val smoothedInverse = nextSmoothed.conjugate()
        val centerCorrection = Quaternion.clampAngle(
            (smoothedInverse * actualCenter).normalized(),
            safeMaxAngle,
        )

        val slices = config.rollingShutterSlices
        val rowCorrections = ArrayList<Quaternion>(slices + 1)
        for (i in 0..slices) {
            val fraction = i.toFloat() / slices.toFloat()
            val rowTimestampNs =
                frameStartTimestampNs + midExposureOffsetNs + (safeSkewNs * fraction).toLong()
            val actualRow = gyroRingBuffer.sampleOrientationAt(rowTimestampNs) ?: actualCenter
            val rawCorrection = (smoothedInverse * actualRow).normalized()
            rowCorrections += Quaternion.clampAngle(rawCorrection, safeMaxAngle)
        }

        FrameStabilizationResult(
            frameTimestampNs = frameStartTimestampNs,
            centerCorrection = centerCorrection,
            rowCorrections = rowCorrections,
            appliedMaxAngleRad = safeMaxAngle,
        )
    }

    companion object {
        private const val NANOS_TO_SECONDS = 1e-9f
        private const val MAX_FRAME_GAP_NS = 500_000_000L // 500ms
        const val MAX_HYPERLAPSE_TAU_SEC = 1.25f

        /**
         * Scales virtual-gimbal smoothing time constant smoothly for Hyperlapse speeds (`4x..30x`)
         * so sped-up handheld motion glides smoothly without harsh micro-jitters.
         */
        fun hyperlapseSmoothingTauSec(
            baseTauSec: Float,
            speedMultiplier: Int,
        ): Float {
            val mult = speedMultiplier.coerceAtLeast(1).toFloat()
            return (baseTauSec * sqrt(mult)).coerceIn(baseTauSec, MAX_HYPERLAPSE_TAU_SEC)
        }
    }
}
