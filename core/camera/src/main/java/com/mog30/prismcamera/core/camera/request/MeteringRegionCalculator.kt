package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.LensFacing
import kotlin.math.roundToInt

/**
 * Pure integer rectangle in Camera2 sensor active-array coordinates (avoids Android framework
 * dependencies during JVM unit tests).
 */
data class SensorRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

object MeteringRegionCalculator {

    private const val DEFAULT_REGION_FRACTION = 0.14f

    /**
     * Maps normalized viewfinder coordinates ([normalizedX], [normalizedY] in [0f..1f] where (0,0)
     * is top-left of the preview surface) into a sensor metering rectangle inside
     * [activeArrayWidth] x [activeArrayHeight], taking into account sensor rotation, front-camera
     * mirroring, and active zoom ratio.
     */
    fun computeMeteringRect(
        normalizedX: Float,
        normalizedY: Float,
        activeArrayWidth: Int,
        activeArrayHeight: Int,
        sensorOrientationDegrees: Int,
        facing: LensFacing,
        zoomRatio: Float = 1f,
        regionFraction: Float = DEFAULT_REGION_FRACTION,
    ): SensorRect {
        require(activeArrayWidth > 0 && activeArrayHeight > 0) {
            "Active array dimensions must be positive"
        }

        val clampedX = normalizedX.coerceIn(0f, 1f)
        val clampedY = normalizedY.coerceIn(0f, 1f)

        // Front camera preview is horizontally mirrored relative to the sensor.
        val viewX = if (facing == LensFacing.FRONT) 1f - clampedX else clampedX
        val viewY = clampedY

        // Map view (portrait/display) normalized coordinates into landscape sensor coordinates.
        val (sensorNormX, sensorNormY) = when (((sensorOrientationDegrees % 360) + 360) % 360) {
            90 -> viewY to (1f - viewX)
            180 -> (1f - viewX) to (1f - viewY)
            270 -> (1f - viewY) to viewX
            else -> viewX to viewY
        }

        // Apply digital/logical zoom crop window centered on the active array.
        val effectiveZoom = zoomRatio.coerceAtLeast(1f)
        val cropWidth = activeArrayWidth / effectiveZoom
        val cropHeight = activeArrayHeight / effectiveZoom
        val cropLeft = (activeArrayWidth - cropWidth) * 0.5f
        val cropTop = (activeArrayHeight - cropHeight) * 0.5f

        val centerX = cropLeft + sensorNormX * cropWidth
        val centerY = cropTop + sensorNormY * cropHeight

        val halfSize = (minOf(cropWidth, cropHeight) * regionFraction * 0.5f).coerceAtLeast(16f)

        val left = (centerX - halfSize).roundToInt().coerceIn(0, activeArrayWidth - 1)
        val top = (centerY - halfSize).roundToInt().coerceIn(0, activeArrayHeight - 1)
        val right = (centerX + halfSize).roundToInt().coerceIn(left + 1, activeArrayWidth)
        val bottom = (centerY + halfSize).roundToInt().coerceIn(top + 1, activeArrayHeight)

        return SensorRect(left = left, top = top, right = right, bottom = bottom)
    }
}
