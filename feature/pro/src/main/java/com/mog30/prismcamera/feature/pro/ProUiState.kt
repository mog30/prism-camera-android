package com.mog30.prismcamera.feature.pro

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities
import com.mog30.prismcamera.core.camera.capability.VideoSizeProfile
import com.mog30.prismcamera.core.camera.request.LiveCameraTelemetry
import com.mog30.prismcamera.core.camera.request.ProCameraSettings

enum class ProControlTab(val shortLabel: String) {
    ISO("ISO"),
    SHUTTER("S"),
    EV("EV"),
    FOCUS("MF"),
    WB("WB"),
    FORMAT("RES"),
}

data class ProControlsUiState(
    val isVisible: Boolean = false,
    val isVideoMode: Boolean = false,
    val isRecordingLocked: Boolean = false,
    val capabilities: ProCapabilities = ProCapabilities.EMPTY,
    val ultraHighRes: UltraHighResCapabilities = UltraHighResCapabilities.UNSUPPORTED,
    val availablePhotoSizes: List<CameraSize> = emptyList(),
    val settings: ProCameraSettings = ProCameraSettings.AUTO,
    val telemetry: LiveCameraTelemetry = LiveCameraTelemetry(),
    val selectedTab: ProControlTab? = null,
    val isoSteps: List<Int> = emptyList(),
    val shutterStepsNs: List<Long> = emptyList(),
) {
    val isHighResAvailable: Boolean
        get() = if (isVideoMode) {
            ultraHighRes.supportsHighResVideo
        } else {
            ultraHighRes.supportsHighResPhoto
        }

    val isHighResActive: Boolean
        get() = settings.isHighResEnabled && isHighResAvailable

    val highResToggleLabel: String?
        get() = if (isVideoMode) {
            ultraHighRes.defaultHighResVideoProfile()?.let { "${it.size.height}p HI-RES" }
        } else {
            ultraHighRes.primaryPhotoBadgeLabel
        }

    val effectivePhotoSizes: List<CameraSize>
        get() = if (isHighResActive && !isVideoMode) {
            ultraHighRes.maxResJpegSizes
        } else {
            availablePhotoSizes
        }

    val effectiveVideoProfiles: List<VideoSizeProfile>
        get() = if (isHighResActive && isVideoMode) {
            ultraHighRes.maxResVideoProfiles
        } else {
            capabilities.supportedVideoProfiles
        }

    val activeVideoProfile: VideoSizeProfile?
        get() = settings.videoResolution?.let { selected ->
            effectiveVideoProfiles.firstOrNull { it.size == selected }
        } ?: if (isHighResActive && isVideoMode) {
            ultraHighRes.defaultHighResVideoProfile()
        } else {
            capabilities.defaultVideoProfile()
        }

    val hasAnyManualOverride: Boolean
        get() = settings != ProCameraSettings.AUTO
}
