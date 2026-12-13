package com.mog30.prismcamera.feature.viewfinder

import android.net.Uri
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HardwareLevel
import com.mog30.prismcamera.core.camera.capability.HighSpeedCapabilities
import com.mog30.prismcamera.core.camera.capability.HyperlapseSettings
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.PortraitBackend
import com.mog30.prismcamera.core.camera.capability.PortraitCapabilityResolver
import com.mog30.prismcamera.core.camera.capability.ResolvedSlowMotionConfig
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.capture.MultiFrameCaptureProgress
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureMode
import com.mog30.prismcamera.core.camera.capture.VideoRecordingState
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.session.CameraSessionState
import com.mog30.prismcamera.core.gl.lut.BuiltInLutLibrary
import com.mog30.prismcamera.core.gl.lut.LutFilterSpec
import com.mog30.prismcamera.core.gl.lut.LutPreset
import com.mog30.prismcamera.core.processing.astro.AstroStackMode
import com.mog30.prismcamera.core.sensors.panorama.PanoramaTrackingSnapshot

enum class CameraMode(
    val label: String,
    val sessionMode: CaptureSessionMode,
) {
    PHOTO("Photo", CaptureSessionMode.AUTO_PHOTO),
    PORTRAIT("Portrait", CaptureSessionMode.PORTRAIT_PHOTO),
    NIGHT("Night", CaptureSessionMode.NIGHT),
    PANORAMA("Panorama", CaptureSessionMode.PANORAMA),
    PRO_PHOTO("Pro", CaptureSessionMode.PRO_PHOTO),
    PRO_VIDEO("Pro Video", CaptureSessionMode.PRO_VIDEO),
    HYPERLAPSE("Hyperlapse", CaptureSessionMode.HYPERLAPSE),
    SLOW_MOTION("Slow-Mo", CaptureSessionMode.SLOW_MOTION),
}

data class FocusIndicatorState(
    val normalizedX: Float,
    val normalizedY: Float,
    val token: Long,
)

data class ViewfinderUiState(
    val hasCameraPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val sessionState: CameraSessionState = CameraSessionState.Closed,
    val availableModes: List<CameraMode> = listOf(
        CameraMode.PHOTO,
        CameraMode.PORTRAIT,
        CameraMode.NIGHT,
        CameraMode.PRO_PHOTO,
        CameraMode.PRO_VIDEO,
        CameraMode.HYPERLAPSE,
    ),
    val selectedMode: CameraMode = CameraMode.PHOTO,
    val isPortraitVideo: Boolean = false,
    val portraitBokehStrength: Float = PortraitCapabilityResolver.DEFAULT_BOKEH_STRENGTH,
    val portraitBackend: PortraitBackend? = null,
    val portraitHasDetectedFace: Boolean = false,
    val supportsPortraitStrengthControl: Boolean = true,
    val isAstroSubMode: Boolean = false,
    val astroStackMode: AstroStackMode = AstroStackMode.STAR_STACK,
    val supportsAstroRawDng: Boolean = false,
    val saveAstroRawDng: Boolean = false,
    val multiFrameProgress: MultiFrameCaptureProgress = MultiFrameCaptureProgress.Idle,
    val panoramaCaptureMode: PanoramaCaptureMode = PanoramaCaptureMode.STANDARD,
    val panoramaTracking: PanoramaTrackingSnapshot = PanoramaTrackingSnapshot(),
    val panoramaStitchStage: String? = null,
    val panoramaStitchProgress: Float = 0f,
    val hyperlapseSettings: HyperlapseSettings = HyperlapseSettings.DEFAULT,
    val isGyroscopeAvailable: Boolean = false,
    val activeLutFilter: LutFilterSpec = LutFilterSpec.NONE,
    val availableLutPresets: List<LutPreset> = BuiltInLutLibrary.presets,
    val isLutPanelExpanded: Boolean = false,
    val activeFacing: LensFacing = LensFacing.BACK,
    val availableLenses: List<PhysicalLensInfo> = emptyList(),
    val activeLens: PhysicalLensInfo? = null,
    val activePhysicalCameraId: String? = null,
    val hardwareLevel: HardwareLevel? = null,
    val previewSize: CameraSize = CameraSize(1920, 1440),
    val sensorOrientation: Int = 90,
    val zoomRatio: Float = 1f,
    val zoomRange: ClosedFloatingPointRange<Float> = 1f..1f,
    val flashMode: FlashMode = FlashMode.OFF,
    val isHighResAvailable: Boolean = false,
    val isHighResEnabled: Boolean = false,
    val highResBadgeLabel: String? = null,
    val isSuperSteadyAvailable: Boolean = false,
    val isSuperSteadyEnabled: Boolean = false,
    val highSpeedCapabilities: HighSpeedCapabilities = HighSpeedCapabilities.UNSUPPORTED,
    val slowMotionSettings: SlowMotionSettings = SlowMotionSettings.DEFAULT,
    val resolvedSlowMotion: ResolvedSlowMotionConfig? = null,
    val isCapturing: Boolean = false,
    val recordingState: VideoRecordingState = VideoRecordingState.Idle,
    val latestMediaUri: Uri? = null,
    val latestMediaIsVideo: Boolean = false,
    val canSwitchFacing: Boolean = false,
    val focusIndicator: FocusIndicatorState? = null,
    val statusMessage: String? = null,
) {
    val isStreaming: Boolean
        get() = sessionState is CameraSessionState.Streaming

    val isVideoMode: Boolean
        get() = selectedMode == CameraMode.PRO_VIDEO

    val isPortraitMode: Boolean
        get() = selectedMode == CameraMode.PORTRAIT

    val isNightMode: Boolean
        get() = selectedMode == CameraMode.NIGHT

    val isPanoramaMode: Boolean
        get() = selectedMode == CameraMode.PANORAMA

    val isHyperlapseMode: Boolean
        get() = selectedMode == CameraMode.HYPERLAPSE

    val isSlowMotionMode: Boolean
        get() = selectedMode == CameraMode.SLOW_MOTION

    val isVideoLikeMode: Boolean
        get() = selectedMode == CameraMode.PRO_VIDEO ||
            selectedMode == CameraMode.HYPERLAPSE ||
            selectedMode == CameraMode.SLOW_MOTION ||
            (selectedMode == CameraMode.PORTRAIT && isPortraitVideo)

    val isLutAvailable: Boolean
        get() = selectedMode != CameraMode.SLOW_MOTION &&
            selectedMode != CameraMode.NIGHT &&
            selectedMode != CameraMode.PANORAMA

    val isRecordingVideo: Boolean
        get() = recordingState is VideoRecordingState.Recording

    val isRecordingBusy: Boolean
        get() = recordingState !is VideoRecordingState.Idle

    val isMultiFrameBusy: Boolean
        get() = multiFrameProgress is MultiFrameCaptureProgress.Capturing ||
            multiFrameProgress is MultiFrameCaptureProgress.Processing

    val isPanoramaSweeping: Boolean
        get() = panoramaTracking.isActive

    val isPanoramaStitching: Boolean
        get() = panoramaStitchStage != null

    val isAnyCaptureBusy: Boolean
        get() = isRecordingBusy || isCapturing || isMultiFrameBusy || isPanoramaSweeping || isPanoramaStitching
}
