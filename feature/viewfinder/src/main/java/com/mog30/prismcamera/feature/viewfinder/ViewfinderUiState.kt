package com.mog30.prismcamera.feature.viewfinder

import android.net.Uri
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HardwareLevel
import com.mog30.prismcamera.core.camera.capability.HighSpeedCapabilities
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.ResolvedSlowMotionConfig
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.capture.VideoRecordingState
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.session.CameraSessionState

enum class CameraMode(
    val label: String,
    val sessionMode: CaptureSessionMode,
) {
    PHOTO("Photo", CaptureSessionMode.AUTO_PHOTO),
    PRO_PHOTO("Pro", CaptureSessionMode.PRO_PHOTO),
    PRO_VIDEO("Pro Video", CaptureSessionMode.PRO_VIDEO),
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
        CameraMode.PRO_PHOTO,
        CameraMode.PRO_VIDEO,
    ),
    val selectedMode: CameraMode = CameraMode.PHOTO,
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

    val isSlowMotionMode: Boolean
        get() = selectedMode == CameraMode.SLOW_MOTION

    val isVideoLikeMode: Boolean
        get() = selectedMode == CameraMode.PRO_VIDEO || selectedMode == CameraMode.SLOW_MOTION

    val isRecordingVideo: Boolean
        get() = recordingState is VideoRecordingState.Recording

    val isRecordingBusy: Boolean
        get() = recordingState !is VideoRecordingState.Idle
}
