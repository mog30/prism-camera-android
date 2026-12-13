package com.mog30.prismcamera.core.camera.capture

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.SizeSelector

enum class PanoramaCaptureMode(
    val label: String,
    val maxSweepDegrees: Float,
) {
    STANDARD("Standard", 180f),
    SPHERICAL_360("360°", 360f),
}

data class PanoramaKeyFrame(
    val index: Int,
    val yuvFrame: CapturedYuvFrame,
    val yawDegrees: Float,
    val pitchDegrees: Float,
    val rollDegrees: Float,
)

data class CapturedPanoramaSequence(
    val mode: PanoramaCaptureMode,
    val frames: List<PanoramaKeyFrame>,
    val horizontalFovDegrees: Float,
    val verticalFovDegrees: Float,
    val jpegOrientationDegrees: Int,
    val sensorOrientationDegrees: Int,
    val facing: LensFacing,
)

object PanoramaSizeSelector {

    private const val MAX_PANO_WIDTH = 1920
    private const val MAX_PANO_HEIGHT = 1440

    /**
     * Picks a lean, memory-safe `YUV_420_888` keyframe resolution (`<= 1920x1440`) matching
     * [targetAspectRatio] so even a 20-frame 360° sweep fits comfortably in mobile RAM while
     * yielding high-resolution stitched panoramas.
     */
    fun chooseKeyframeYuvSize(
        available: List<CameraSize>,
        targetAspectRatio: Float = 4f / 3f,
    ): CameraSize? {
        if (available.isEmpty()) return null
        val bounded = available.filter {
            it.width <= MAX_PANO_WIDTH && it.height <= MAX_PANO_HEIGHT
        }
        val pool = bounded.ifEmpty { listOf(available.minBy { it.area }) }
        return SizeSelector.chooseOptimalPreviewSize(
            available = pool,
            targetAspectRatio = targetAspectRatio,
            maxWidth = MAX_PANO_WIDTH,
            maxHeight = MAX_PANO_HEIGHT,
        )
    }
}
