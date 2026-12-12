package com.mog30.prismcamera.core.camera.session

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.LogicalCameraInfo
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo

enum class CameraErrorReason {
    PERMISSION_DENIED,
    CAMERA_IN_USE,
    MAX_CAMERAS_IN_USE,
    CAMERA_DISABLED,
    CAMERA_DEVICE_ERROR,
    CAMERA_SERVICE_ERROR,
    SESSION_CONFIG_FAILED,
    NO_CAMERA_AVAILABLE,
    UNKNOWN,
}

sealed interface CameraSessionState {
    data object Closed : CameraSessionState

    data class Opening(
        val logicalCamera: LogicalCameraInfo,
        val targetLens: PhysicalLensInfo,
    ) : CameraSessionState

    data class Streaming(
        val logicalCamera: LogicalCameraInfo,
        val activeLens: PhysicalLensInfo,
        val activePhysicalCameraId: String?,
        val previewSize: CameraSize,
        val zoomRatio: Float,
        val sensorOrientation: Int,
    ) : CameraSessionState

    data class Error(
        val reason: CameraErrorReason,
        val message: String,
    ) : CameraSessionState
}
