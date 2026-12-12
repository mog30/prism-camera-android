package com.mog30.prismcamera.core.camera.capability

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val FULL_FRAME_35MM_DIAGONAL_MM = 43.266615f
private const val DEFAULT_ASPECT_TOLERANCE = 0.05f

object SizeSelector {

    /**
     * Selects the largest preview size that fits within [maxWidth] x [maxHeight] and matches
     * [targetAspectRatio] (width / height in landscape sensor coordinates) within tolerance.
     */
    fun chooseOptimalPreviewSize(
        available: List<CameraSize>,
        targetAspectRatio: Float,
        maxWidth: Int,
        maxHeight: Int,
        aspectTolerance: Float = DEFAULT_ASPECT_TOLERANCE,
    ): CameraSize {
        require(available.isNotEmpty()) { "Available preview sizes list must not be empty" }

        val normalizedRatio = if (targetAspectRatio >= 1f) targetAspectRatio else 1f / targetAspectRatio
        val bounded = available.filter { it.width <= maxWidth && it.height <= maxHeight }
        val candidates = bounded.ifEmpty { available }

        val ratioMatched = candidates.filter { size ->
            val ratio = maxOf(size.aspectRatio, if (size.aspectRatio > 0f) 1f / size.aspectRatio else 0f)
            abs(ratio - normalizedRatio) <= aspectTolerance
        }

        if (ratioMatched.isNotEmpty()) {
            return ratioMatched.maxBy { it.area }
        }

        return candidates.minWith(
            compareBy<CameraSize> { size ->
                val ratio = maxOf(size.aspectRatio, if (size.aspectRatio > 0f) 1f / size.aspectRatio else 0f)
                abs(ratio - normalizedRatio)
            }.thenByDescending { it.area },
        )
    }

    /**
     * Selects the highest-resolution still-capture (JPEG) size matching [targetAspectRatio].
     */
    fun chooseOptimalJpegSize(
        available: List<CameraSize>,
        targetAspectRatio: Float,
        aspectTolerance: Float = DEFAULT_ASPECT_TOLERANCE,
    ): CameraSize {
        require(available.isNotEmpty()) { "Available JPEG sizes list must not be empty" }

        val normalizedRatio = if (targetAspectRatio >= 1f) targetAspectRatio else 1f / targetAspectRatio
        val ratioMatched = available.filter { size ->
            val ratio = maxOf(size.aspectRatio, if (size.aspectRatio > 0f) 1f / size.aspectRatio else 0f)
            abs(ratio - normalizedRatio) <= aspectTolerance
        }

        return (ratioMatched.ifEmpty { available }).maxBy { it.area }
    }

    /**
     * Computes 35mm-equivalent focal length from physical lens focal length and sensor dimensions.
     */
    fun computeEquivalent35mmFocalLength(
        focalLengthMm: Float,
        sensorWidthMm: Float,
        sensorHeightMm: Float,
    ): Float {
        if (focalLengthMm <= 0f || sensorWidthMm <= 0f || sensorHeightMm <= 0f) {
            return 0f
        }
        val sensorDiagonalMm = hypot(sensorWidthMm.toDouble(), sensorHeightMm.toDouble()).toFloat()
        if (sensorDiagonalMm <= 0f) return 0f
        return focalLengthMm * (FULL_FRAME_35MM_DIAGONAL_MM / sensorDiagonalMm)
    }

    /**
     * Computes relative zoom factor of [targetEq35mm] compared to the primary 1x wide lens [mainEq35mm].
     */
    fun computeLensZoomFactor(
        targetEq35mm: Float,
        mainEq35mm: Float,
    ): Float {
        if (targetEq35mm <= 0f || mainEq35mm <= 0f) return 1f
        val raw = targetEq35mm / mainEq35mm
        // Round to 1 decimal place for deterministic UI/zoom presets (e.g., 0.6f, 1.0f, 2.0f, 3.0f, 5.0f).
        return (raw * 10f).roundToInt() / 10f
    }

    fun formatZoomLabel(zoomFactor: Float): String {
        val rounded = (zoomFactor * 10f).roundToInt() / 10f
        val intPart = rounded.toInt()
        return if (abs(rounded - intPart) < 0.05f) {
            "${intPart}x"
        } else {
            "${rounded}x"
        }
    }
}

internal fun normalizeLensZoomFactors(lenses: List<PhysicalLensInfo>): List<PhysicalLensInfo> {
    if (lenses.isEmpty()) return emptyList()
    if (lenses.size == 1) {
        val single = lenses.first()
        return listOf(single.copy(zoomFactor = 1f, zoomLabel = SizeSelector.formatZoomLabel(1f)))
    }

    // Identify the main wide lens: closest 35mm-equivalent focal length to standard smartphone main
    // camera (~24-26mm), preferring larger max JPEG resolution if focal lengths are close.
    val mainLens = lenses.minWith(
        compareBy<PhysicalLensInfo> { lens ->
            val eq = lens.equivalent35mmFocalLengthMm
            if (eq > 0f) abs(eq - 25f) else Float.MAX_VALUE
        }.thenByDescending { it.supportedJpegSizes.maxOfOrNull(CameraSize::area) ?: 0L },
    )
    val mainEq35 = mainLens.equivalent35mmFocalLengthMm

    return lenses
        .map { lens ->
            val zoom = if (lens.physicalCameraId == mainLens.physicalCameraId) {
                1f
            } else {
                SizeSelector.computeLensZoomFactor(lens.equivalent35mmFocalLengthMm, mainEq35)
                    .coerceAtLeast(0.1f)
            }
            lens.copy(
                zoomFactor = zoom,
                zoomLabel = SizeSelector.formatZoomLabel(zoom),
            )
        }
        .sortedBy { it.zoomFactor }
}
