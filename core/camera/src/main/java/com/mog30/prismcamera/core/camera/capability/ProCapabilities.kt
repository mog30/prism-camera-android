package com.mog30.prismcamera.core.camera.capability

enum class FocusDistanceCalibration {
    UNCALIBRATED,
    APPROXIMATE,
    CALIBRATED,
}

data class VideoSizeProfile(
    val size: CameraSize,
    val maxSupportedFps: Int,
    val availableFpsRanges: List<IntRange>,
) {
    val availableTargetFps: List<Int>
        get() = availableFpsRanges
            .map { it.last }
            .distinct()
            .sorted()

    fun bestFpsRangeFor(targetFps: Int): IntRange? =
        VideoCapabilityFilter.selectBestFpsRangeForTarget(availableFpsRanges, targetFps)
}

/**
 * Hardware-reported manual/Pro capabilities for a Camera2 logical or physical device.
 * Every range and resolution is queried dynamically from [android.hardware.camera2.CameraCharacteristics].
 */
data class ProCapabilities(
    val supportsManualSensor: Boolean = false,
    val supportsManualPostProcessing: Boolean = false,
    val isoRange: IntRange? = null,
    val exposureTimeRangeNs: LongRange? = null,
    val aeCompensationRange: IntRange = 0..0,
    val aeCompensationStepEv: Float = 0f,
    val minFocusDistanceDiopters: Float = 0f,
    val focusDistanceCalibration: FocusDistanceCalibration = FocusDistanceCalibration.UNCALIBRATED,
    val supportsManualFocus: Boolean = false,
    val supportsManualWhiteBalance: Boolean = false,
    val supportedVideoProfiles: List<VideoSizeProfile> = emptyList(),
) {
    val supportsManualExposure: Boolean
        get() = supportsManualSensor && isoRange != null && exposureTimeRangeNs != null

    val supportsExposureCompensation: Boolean
        get() = aeCompensationStepEv > 0f && aeCompensationRange.first < aeCompensationRange.last

    fun videoProfileFor(size: CameraSize): VideoSizeProfile? =
        supportedVideoProfiles.firstOrNull { it.size == size }

    fun defaultVideoProfile(): VideoSizeProfile? {
        if (supportedVideoProfiles.isEmpty()) return null
        // Prefer standard 16:9 UHD/FHD if reported by HAL, otherwise largest available video size.
        val sixteenByNine = supportedVideoProfiles.filter { profile ->
            val ratio = profile.size.aspectRatio
            kotlin.math.abs(ratio - 16f / 9f) <= 0.05f
        }
        return sixteenByNine.firstOrNull { it.size.width <= 3840 && it.size.height <= 2160 }
            ?: sixteenByNine.firstOrNull()
            ?: supportedVideoProfiles.first()
    }

    companion object {
        val EMPTY = ProCapabilities()
    }
}
