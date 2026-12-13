package com.mog30.prismcamera.core.camera.capability

import kotlin.math.atan

enum class TimestampSource {
    REALTIME,
    UNKNOWN,
}

/**
 * Normalized pinhole optical intrinsics and timestamp clock metadata for a camera sensor.
 *
 * Focal lengths (`fxNorm`, `fyNorm`) and principal point (`cxNorm`, `cyNorm`) are normalized by
 * `SENSOR_INFO_ACTIVE_ARRAY_SIZE` so homography math `K * R * K^-1` remains resolution-independent
 * across preview and recording surfaces.
 */
data class CameraOpticalIntrinsics(
    val fxNorm: Float,
    val fyNorm: Float,
    val cxNorm: Float = 0.5f,
    val cyNorm: Float = 0.5f,
    val activeArrayWidth: Int = 0,
    val activeArrayHeight: Int = 0,
    val isCalibratedByHal: Boolean = false,
    val timestampSource: TimestampSource = TimestampSource.UNKNOWN,
) {
    fun effectiveFocalNorm(zoomRatio: Float): Pair<Float, Float> {
        val z = zoomRatio.coerceAtLeast(0.5f)
        return (fxNorm * z) to (fyNorm * z)
    }

    /**
     * Computes the maximum safe angular correction (in radians) that keeps every corner of the
     * stabilized frame strictly inside the input texture bounds for a given [cropMarginFraction]
     * (per edge, e.g. `0.12f` = 12% margin on each side -> 76% inner frame).
     */
    fun maxSafeCorrectionAngleRad(
        cropMarginFraction: Float,
        zoomRatio: Float = 1f,
    ): Float = OpticalIntrinsicsCalculator.computeMaxSafeAngleRad(
        fxNorm = fxNorm,
        fyNorm = fyNorm,
        cropMarginFraction = cropMarginFraction,
        zoomRatio = zoomRatio,
    )

    companion object {
        // Fallback ~26mm smartphone wide-angle normalized focal length.
        val DEFAULT = CameraOpticalIntrinsics(
            fxNorm = 0.72f,
            fyNorm = 0.96f,
            cxNorm = 0.5f,
            cyNorm = 0.5f,
            isCalibratedByHal = false,
            timestampSource = TimestampSource.UNKNOWN,
        )
    }
}

object OpticalIntrinsicsCalculator {

    private const val CORNER_SAFETY_FACTOR = 0.85f
    private const val MIN_ANGLE_RAD = 0.02f
    private const val MAX_ANGLE_RAD = 0.25f

    /**
     * Extracts normalized intrinsics from `CameraCharacteristics.LENS_INTRINSIC_CALIBRATION`
     * `[fx, fy, cx, cy, s]` in `SENSOR_INFO_ACTIVE_ARRAY_SIZE` pixel coordinates.
     */
    fun fromHalCalibration(
        calibration: FloatArray,
        activeWidth: Int,
        activeHeight: Int,
        timestampSource: TimestampSource,
    ): CameraOpticalIntrinsics? {
        if (calibration.size < 4 || activeWidth <= 0 || activeHeight <= 0) return null
        val fx = calibration[0]
        val fy = calibration[1]
        val cx = calibration[2]
        val cy = calibration[3]
        if (!fx.isFinite() || !fy.isFinite() || fx <= 0f || fy <= 0f) return null

        val fxNorm = fx / activeWidth.toFloat()
        val fyNorm = fy / activeHeight.toFloat()
        val cxNorm = (cx / activeWidth.toFloat()).coerceIn(0.3f, 0.7f)
        val cyNorm = (cy / activeHeight.toFloat()).coerceIn(0.3f, 0.7f)

        return CameraOpticalIntrinsics(
            fxNorm = fxNorm,
            fyNorm = fyNorm,
            cxNorm = cxNorm,
            cyNorm = cyNorm,
            activeArrayWidth = activeWidth,
            activeArrayHeight = activeHeight,
            isCalibratedByHal = true,
            timestampSource = timestampSource,
        )
    }

    /**
     * Computes pinhole normalized intrinsics directly from physical lens focal length (mm) and
     * `SENSOR_INFO_PHYSICAL_SIZE` (mm) when HAL does not report `LENS_INTRINSIC_CALIBRATION`.
     */
    fun fromPhysicalSensor(
        focalLengthMm: Float,
        sensorWidthMm: Float,
        sensorHeightMm: Float,
        activeWidth: Int,
        activeHeight: Int,
        timestampSource: TimestampSource,
    ): CameraOpticalIntrinsics {
        if (focalLengthMm <= 0f || sensorWidthMm <= 0f || sensorHeightMm <= 0f) {
            return CameraOpticalIntrinsics.DEFAULT.copy(
                activeArrayWidth = activeWidth,
                activeArrayHeight = activeHeight,
                timestampSource = timestampSource,
            )
        }
        return CameraOpticalIntrinsics(
            fxNorm = focalLengthMm / sensorWidthMm,
            fyNorm = focalLengthMm / sensorHeightMm,
            cxNorm = 0.5f,
            cyNorm = 0.5f,
            activeArrayWidth = activeWidth,
            activeArrayHeight = activeHeight,
            isCalibratedByHal = false,
            timestampSource = timestampSource,
        )
    }

    fun computeMaxSafeAngleRad(
        fxNorm: Float,
        fyNorm: Float,
        cropMarginFraction: Float,
        zoomRatio: Float = 1f,
    ): Float {
        val margin = cropMarginFraction.coerceIn(0.02f, 0.30f)
        val innerScale = 1f - 2f * margin
        val z = zoomRatio.coerceAtLeast(0.5f)
        val effFx = (fxNorm * z).coerceAtLeast(0.2f)
        val effFy = (fyNorm * z).coerceAtLeast(0.2f)

        val deltaX = atan(0.5 / effFx) - atan(0.5 * innerScale / effFx)
        val deltaY = atan(0.5 / effFy) - atan(0.5 * innerScale / effFy)
        val conservative = minOf(deltaX, deltaY).toFloat() * CORNER_SAFETY_FACTOR
        return conservative.coerceIn(MIN_ANGLE_RAD, MAX_ANGLE_RAD)
    }
}
