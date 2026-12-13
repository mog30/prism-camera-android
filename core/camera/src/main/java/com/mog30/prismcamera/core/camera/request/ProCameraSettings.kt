package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities

enum class CaptureSessionMode {
    AUTO_PHOTO,
    PRO_PHOTO,
    PRO_VIDEO,
    SLOW_MOTION,
    PORTRAIT_PHOTO,
    PORTRAIT_VIDEO,
    NIGHT,
    ASTRO,
    HYPERLAPSE,
    PANORAMA,
    PANORAMA_360,
}

/**
 * Manual override settings for Pro Photo, Pro Video, and Ultra High-Res modes.
 * Any nullable parameter left `null` delegates control back to the camera HAL's auto pipeline.
 */
data class ProCameraSettings(
    val iso: Int? = null,
    val exposureTimeNs: Long? = null,
    val exposureCompensationIndex: Int = 0,
    val focusDistanceDiopters: Float? = null,
    val whiteBalanceKelvin: Int? = null,
    val photoResolution: CameraSize? = null,
    val videoResolution: CameraSize? = null,
    val videoTargetFps: Int? = null,
    val isHighResEnabled: Boolean = false,
) {
    val isManualExposure: Boolean
        get() = iso != null || exposureTimeNs != null

    val isManualFocus: Boolean
        get() = focusDistanceDiopters != null

    val isManualWhiteBalance: Boolean
        get() = whiteBalanceKelvin != null

    /**
     * Clamps every manual parameter safely to the active camera/lens [capabilities],
     * [availablePhotoSizes], and [ultraHighRes] (e.g., when switching between physical lenses).
     */
    fun coercedTo(
        capabilities: ProCapabilities,
        availablePhotoSizes: List<CameraSize>,
        ultraHighRes: UltraHighResCapabilities = UltraHighResCapabilities.UNSUPPORTED,
        isVideoMode: Boolean = false,
    ): ProCameraSettings {
        val validIso = if (capabilities.supportsManualExposure) {
            iso?.coerceIn(capabilities.isoRange!!.first, capabilities.isoRange.last)
        } else {
            null
        }

        val validExposureNs = if (capabilities.supportsManualExposure) {
            exposureTimeNs?.coerceIn(
                capabilities.exposureTimeRangeNs!!.first,
                capabilities.exposureTimeRangeNs.last,
            )
        } else {
            null
        }

        val validEv = if (capabilities.supportsExposureCompensation) {
            exposureCompensationIndex.coerceIn(
                capabilities.aeCompensationRange.first,
                capabilities.aeCompensationRange.last,
            )
        } else {
            0
        }

        val validFocus = if (capabilities.supportsManualFocus) {
            focusDistanceDiopters?.coerceIn(0f, capabilities.minFocusDistanceDiopters)
        } else {
            null
        }

        val validWb = if (capabilities.supportsManualWhiteBalance) {
            whiteBalanceKelvin?.coerceIn(
                ColorTemperatureConverter.MIN_KELVIN,
                ColorTemperatureConverter.MAX_KELVIN,
            )
        } else {
            null
        }

        val validHighRes = isHighResEnabled && if (isVideoMode) {
            ultraHighRes.supportsHighResVideo
        } else {
            ultraHighRes.supportsHighResPhoto
        }

        val photoCandidates = if (validHighRes && !isVideoMode) {
            ultraHighRes.maxResJpegSizes
        } else {
            availablePhotoSizes
        }
        val validPhotoSize = photoResolution?.takeIf { it in photoCandidates }

        val matchedVideoProfile = if (validHighRes && isVideoMode) {
            videoResolution?.let(ultraHighRes::videoProfileFor)
                ?: ultraHighRes.defaultHighResVideoProfile()
        } else {
            videoResolution?.let(capabilities::videoProfileFor)
                ?: capabilities.defaultVideoProfile()
        }
        val validVideoSize = videoResolution?.takeIf { size ->
            if (validHighRes && isVideoMode) {
                ultraHighRes.videoProfileFor(size) != null
            } else {
                capabilities.videoProfileFor(size) != null
            }
        }
        val validVideoFps = videoTargetFps?.let { requestedFps ->
            matchedVideoProfile?.bestFpsRangeFor(requestedFps)?.last
        }

        return copy(
            iso = validIso,
            exposureTimeNs = validExposureNs,
            exposureCompensationIndex = validEv,
            focusDistanceDiopters = validFocus,
            whiteBalanceKelvin = validWb,
            photoResolution = validPhotoSize,
            videoResolution = validVideoSize,
            videoTargetFps = validVideoFps,
            isHighResEnabled = validHighRes,
        )
    }

    companion object {
        val AUTO = ProCameraSettings()
    }
}

/**
 * Real-time per-frame hardware telemetry extracted from Camera2 [android.hardware.camera2.TotalCaptureResult].
 */
data class LiveCameraTelemetry(
    val iso: Int? = null,
    val exposureTimeNs: Long? = null,
    val focusDistanceDiopters: Float? = null,
    val estimatedWhiteBalanceKelvin: Int? = null,
    val aperture: Float? = null,
    val frameDurationNs: Long? = null,
)
