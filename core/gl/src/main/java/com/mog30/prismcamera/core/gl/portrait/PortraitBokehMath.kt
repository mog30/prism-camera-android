package com.mog30.prismcamera.core.gl.portrait

import com.mog30.prismcamera.core.camera.request.PortraitFocusMask
import kotlin.math.sqrt

/**
 * Shared pure-math helpers for software Portrait Bokeh (Circle-of-Confusion smoothstep mask and
 * EXIF orientation mapping into raw JPEG pixel coordinates).
 */
object PortraitBokehMath {

    private const val INNER_SHARP_THRESHOLD = 0.78f
    private const val OUTER_FULL_BLUR_THRESHOLD = 1.85f
    private const val SHOULDER_WIDEN_FACTOR = 0.35f

    /**
     * Computes Circle-of-Confusion blur weight in `[0f..1f]` for normalized coordinates `(u, v)`
     * relative to [mask] and [bokehStrength]. Returns `0f` inside the core subject ellipse so the
     * subject remains 100% sharp.
     */
    fun computeCircleOfConfusion(
        u: Float,
        v: Float,
        mask: PortraitFocusMask,
        bokehStrength: Float,
    ): Float {
        val strength = bokehStrength.coerceIn(0f, 1f)
        if (strength <= 0.001f) return 0f

        val rx = mask.radiusX.coerceAtLeast(0.05f)
        val ry = mask.radiusY.coerceAtLeast(0.05f)
        val dx = u - mask.centerX
        val dy = v - mask.centerY

        val shoulderBoost = if (dy > 0f) {
            1f + SHOULDER_WIDEN_FACTOR * (dy / ry).coerceIn(0f, 1.5f)
        } else {
            1f
        }
        val normX = dx / (rx * shoulderBoost)
        val normY = dy / ry
        val dist = sqrt(normX * normX + normY * normY)

        val t = ((dist - INNER_SHARP_THRESHOLD) / (OUTER_FULL_BLUR_THRESHOLD - INNER_SHARP_THRESHOLD))
            .coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        return smooth * strength
    }

    /**
     * Maps an upright display [PortraitFocusMask] into raw JPEG buffer pixel coordinates based on
     * EXIF orientation degrees (`0`, `90`, `180`, `270` clockwise display rotation).
     */
    fun mapUprightMaskToRawBuffer(
        uprightMask: PortraitFocusMask,
        exifClockwiseDegrees: Int,
    ): PortraitFocusMask {
        val rot = ((exifClockwiseDegrees % 360) + 360) % 360
        return when (rot) {
            90 -> uprightMask.copy(
                centerX = uprightMask.centerY,
                centerY = 1f - uprightMask.centerX,
                radiusX = uprightMask.radiusY,
                radiusY = uprightMask.radiusX,
            )

            180 -> uprightMask.copy(
                centerX = 1f - uprightMask.centerX,
                centerY = 1f - uprightMask.centerY,
            )

            270 -> uprightMask.copy(
                centerX = 1f - uprightMask.centerY,
                centerY = uprightMask.centerX,
                radiusX = uprightMask.radiusY,
                radiusY = uprightMask.radiusX,
            )

            else -> uprightMask
        }
    }
}
