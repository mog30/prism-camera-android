package com.mog30.prismcamera.feature.viewfinder

import android.net.Uri
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HardwareLevel
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.session.CameraSessionState

enum class CameraMode(val label: String) {
    PHOTO("Photo"),
}

data class FocusIndicatorState(
    val normalizedX: Float,
    val normalizedY: Float,
    val token: Long,
)

data class ViewfinderUiState(
    val hasCameraPermission: Boolean = false,
    val sessionState: CameraSessionState = CameraSessionState.Closed,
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
    val isCapturing: Boolean = false,
    val latestPhotoUri: Uri? = null,
    val canSwitchFacing: Boolean = false,
    val focusIndicator: FocusIndicatorState? = null,
    val statusMessage: String? = null,
) {
    val isStreaming: Boolean
        get() = sessionState is CameraSessionState.Streaming
}
