package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.LensFacing

/**
 * Elliptical subject focus region in upright normalized display/image coordinates:
 * `(0, 0)` = top-left, `(1, 1)` = bottom-right.
 */
data class PortraitFocusMask(
    val centerX: Float = 0.5f,
    val centerY: Float = 0.44f,
    val radiusX: Float = 0.24f,
    val radiusY: Float = 0.32f,
    val hasDetectedFace: Boolean = false,
) {
    companion object {
        val DEFAULT = PortraitFocusMask()
    }
}

/**
 * Pure geometry mapper projecting Camera2 `STATISTICS_FACES` sensor active-array rectangles and
 * viewfinder tap points into upright normalized [PortraitFocusMask] coordinates.
 */
object PortraitFocusMapper {

    private const val FACE_RADIUS_X_EXPANSION = 1.45f
    private const val FACE_RADIUS_Y_EXPANSION = 1.65f
    private const val MIN_RADIUS_X = 0.14f
    private const val MAX_RADIUS_X = 0.44f
    private const val MIN_RADIUS_Y = 0.18f
    private const val MAX_RADIUS_Y = 0.50f
    private const val TAP_RADIUS_X = 0.22f
    private const val TAP_RADIUS_Y = 0.28f

    fun fromSensorFaceBounds(
        faceRect: SensorRect,
        activeArrayWidth: Int,
        activeArrayHeight: Int,
        sensorOrientationDegrees: Int,
        facing: LensFacing,
        zoomRatio: Float = 1f,
    ): PortraitFocusMask {
        if (activeArrayWidth <= 0 || activeArrayHeight <= 0 || faceRect.width <= 0 || faceRect.height <= 0) {
            return PortraitFocusMask.DEFAULT
        }

        val effectiveZoom = zoomRatio.coerceAtLeast(1f)
        val cropWidth = activeArrayWidth / effectiveZoom
        val cropHeight = activeArrayHeight / effectiveZoom
        val cropLeft = (activeArrayWidth - cropWidth) * 0.5f
        val cropTop = (activeArrayHeight - cropHeight) * 0.5f

        val (x1, y1) = sensorPixelToDisplayNorm(
            sensorX = faceRect.left.toFloat(),
            sensorY = faceRect.top.toFloat(),
            cropLeft = cropLeft,
            cropTop = cropTop,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
            sensorOrientationDegrees = sensorOrientationDegrees,
            facing = facing,
        )
        val (x2, y2) = sensorPixelToDisplayNorm(
            sensorX = faceRect.right.toFloat(),
            sensorY = faceRect.bottom.toFloat(),
            cropLeft = cropLeft,
            cropTop = cropTop,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
            sensorOrientationDegrees = sensorOrientationDegrees,
            facing = facing,
        )

        val minX = minOf(x1, x2).coerceIn(0f, 1f)
        val maxX = maxOf(x1, x2).coerceIn(0f, 1f)
        val minY = minOf(y1, y2).coerceIn(0f, 1f)
        val maxY = maxOf(y1, y2).coerceIn(0f, 1f)

        val rawWidth = (maxX - minX).coerceAtLeast(0.04f)
        val rawHeight = (maxY - minY).coerceAtLeast(0.04f)

        val centerX = ((minX + maxX) * 0.5f).coerceIn(0.1f, 0.9f)
        // Bias slightly downward to keep head + upper shoulders crisp.
        val centerY = ((minY + maxY) * 0.5f + rawHeight * 0.12f).coerceIn(0.1f, 0.9f)
        val radiusX = (rawWidth * 0.5f * FACE_RADIUS_X_EXPANSION).coerceIn(MIN_RADIUS_X, MAX_RADIUS_X)
        val radiusY = (rawHeight * 0.5f * FACE_RADIUS_Y_EXPANSION).coerceIn(MIN_RADIUS_Y, MAX_RADIUS_Y)

        return PortraitFocusMask(
            centerX = centerX,
            centerY = centerY,
            radiusX = radiusX,
            radiusY = radiusY,
            hasDetectedFace = true,
        )
    }

    fun fromTapPoint(
        normalizedX: Float,
        normalizedY: Float,
    ): PortraitFocusMask = PortraitFocusMask(
        centerX = normalizedX.coerceIn(0.08f, 0.92f),
        centerY = normalizedY.coerceIn(0.08f, 0.92f),
        radiusX = TAP_RADIUS_X,
        radiusY = TAP_RADIUS_Y,
        hasDetectedFace = false,
    )

    fun smoothTowards(
        current: PortraitFocusMask,
        target: PortraitFocusMask,
        alpha: Float = 0.28f,
    ): PortraitFocusMask {
        val a = alpha.coerceIn(0.05f, 1f)
        val inv = 1f - a
        return PortraitFocusMask(
            centerX = current.centerX * inv + target.centerX * a,
            centerY = current.centerY * inv + target.centerY * a,
            radiusX = current.radiusX * inv + target.radiusX * a,
            radiusY = current.radiusY * inv + target.radiusY * a,
            hasDetectedFace = target.hasDetectedFace,
        )
    }

    private fun sensorPixelToDisplayNorm(
        sensorX: Float,
        sensorY: Float,
        cropLeft: Float,
        cropTop: Float,
        cropWidth: Float,
        cropHeight: Float,
        sensorOrientationDegrees: Int,
        facing: LensFacing,
    ): Pair<Float, Float> {
        val sensorNormX = ((sensorX - cropLeft) / cropWidth).coerceIn(0f, 1f)
        val sensorNormY = ((sensorY - cropTop) / cropHeight).coerceIn(0f, 1f)

        val (viewX, viewY) = when (((sensorOrientationDegrees % 360) + 360) % 360) {
            90 -> (1f - sensorNormY) to sensorNormX
            180 -> (1f - sensorNormX) to (1f - sensorNormY)
            270 -> sensorNormY to (1f - sensorNormX)
            else -> sensorNormX to sensorNormY
        }

        val displayX = if (facing == LensFacing.FRONT) 1f - viewX else viewX
        return displayX.coerceIn(0f, 1f) to viewY.coerceIn(0f, 1f)
    }
}
