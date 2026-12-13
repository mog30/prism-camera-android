package com.mog30.prismcamera.core.camera.capability

import kotlin.math.abs
import kotlin.math.roundToInt

enum class SensorPixelMode {
    DEFAULT,
    MAXIMUM_RESOLUTION,
}

/**
 * Hardware-reported Ultra High Resolution Sensor capabilities extracted from
 * [android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION].
 */
data class UltraHighResCapabilities(
    val isSupported: Boolean = false,
    val maxResJpegSizes: List<CameraSize> = emptyList(),
    val maxResPreviewSizes: List<CameraSize> = emptyList(),
    val maxResVideoProfiles: List<VideoSizeProfile> = emptyList(),
    val maxResActiveArraySize: CameraSize? = null,
    val hasMandatoryMaxResCombinations: Boolean = false,
    val requiresPhysicalPinning: Boolean = false,
) {
    val supportsHighResPhoto: Boolean
        get() = isSupported && maxResJpegSizes.isNotEmpty()

    val supportsHighResVideo: Boolean
        get() = isSupported && maxResVideoProfiles.isNotEmpty()

    val primaryPhotoSize: CameraSize?
        get() = maxResJpegSizes.firstOrNull()

    val primaryPhotoBadgeLabel: String?
        get() = primaryPhotoSize?.let(UltraHighResFilter::formatRoundedMegapixelBadge)

    fun videoProfileFor(size: CameraSize): VideoSizeProfile? =
        maxResVideoProfiles.firstOrNull { it.size == size }

    fun defaultHighResVideoProfile(): VideoSizeProfile? {
        if (maxResVideoProfiles.isEmpty()) return null
        val sixteenByNine = maxResVideoProfiles.filter { profile ->
            abs(profile.size.aspectRatio - 16f / 9f) <= 0.05f
        }
        return sixteenByNine.firstOrNull() ?: maxResVideoProfiles.first()
    }

    companion object {
        val UNSUPPORTED = UltraHighResCapabilities()
    }
}

/**
 * Pure filtering and capability resolution helpers for `ULTRA_HIGH_RESOLUTION_SENSOR` modules.
 */
object UltraHighResFilter {

    fun formatRoundedMegapixelBadge(size: CameraSize): String {
        val mp = (size.area / 1_000_000.0).roundToInt().coerceAtLeast(1)
        return "$mp MP"
    }

    /**
     * Resolves the effective [UltraHighResCapabilities] for the currently active ([logical], [activeLens])
     * pair. Accounts for HALs where max-resolution is advertised either directly on the logical
     * camera (typically for the primary 1x sensor) or exclusively on a specific physical camera ID.
     */
    fun effectiveCapabilities(
        logical: LogicalCameraInfo,
        activeLens: PhysicalLensInfo,
    ): UltraHighResCapabilities {
        if (activeLens.ultraHighResCapabilities.isSupported) {
            val needsPinning = !logical.ultraHighResCapabilities.isSupported &&
                activeLens.physicalCameraId != logical.cameraId
            return activeLens.ultraHighResCapabilities.copy(
                requiresPhysicalPinning = activeLens.ultraHighResCapabilities.requiresPhysicalPinning ||
                    needsPinning,
            )
        }
        if (
            logical.ultraHighResCapabilities.isSupported &&
            activeLens.physicalCameraId == logical.defaultLens.physicalCameraId
        ) {
            return logical.ultraHighResCapabilities
        }
        return UltraHighResCapabilities.UNSUPPORTED
    }

    fun chooseHighResJpegSize(
        capabilities: UltraHighResCapabilities,
        preferredSize: CameraSize?,
        targetAspectRatio: Float,
    ): CameraSize? {
        if (!capabilities.supportsHighResPhoto) return null
        val sizes = capabilities.maxResJpegSizes
        preferredSize?.takeIf { it in sizes }?.let { return it }
        return SizeSelector.chooseOptimalJpegSize(
            available = sizes,
            targetAspectRatio = targetAspectRatio,
        )
    }

    fun chooseHighResPreviewSize(
        defaultPreviewSizes: List<CameraSize>,
        maxResPreviewSizes: List<CameraSize>,
        targetAspectRatio: Float,
        maxWidth: Int = 1920,
        maxHeight: Int = 1440,
    ): CameraSize? {
        val source = maxResPreviewSizes.ifEmpty { defaultPreviewSizes }
        if (source.isEmpty()) return null
        return SizeSelector.chooseOptimalPreviewSize(
            available = source,
            targetAspectRatio = targetAspectRatio,
            maxWidth = maxWidth,
            maxHeight = maxHeight,
        )
    }
}
