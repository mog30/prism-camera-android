package com.mog30.prismcamera.core.camera.capability

import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import kotlin.math.roundToInt

enum class PortraitBackend {
    HARDWARE_EXTENSION_BOKEH,
    GL_BOKEH_FALLBACK,
}

/**
 * Dynamically inspected hardware portrait / bokeh capabilities for a logical camera device,
 * populated from [android.hardware.camera2.CameraExtensionCharacteristics] (`EXTENSION_BOKEH`),
 * face detection metadata, and depth output capabilities.
 */
data class PortraitBokehCapabilities(
    val supportsExtensionBokeh: Boolean = false,
    val supportsExtensionStrength: Boolean = false,
    val extensionPreviewSizes: List<CameraSize> = emptyList(),
    val extensionSurfaceTextureSizes: List<CameraSize> = emptyList(),
    val extensionJpegSizes: List<CameraSize> = emptyList(),
    val supportsZoomInExtension: Boolean = false,
    val supportsTapFocusInExtension: Boolean = false,
    val supportsFlashInExtension: Boolean = false,
    val estimatedCaptureLatencyMaxMs: Long = 0L,
    val supportsFaceDetection: Boolean = false,
    val maxFaceCount: Int = 0,
    val supportsDepthOutput: Boolean = false,
) {
    val canUseHardwareExtensionPhoto: Boolean
        get() = supportsExtensionBokeh &&
            (extensionPreviewSizes.isNotEmpty() || extensionSurfaceTextureSizes.isNotEmpty()) &&
            extensionJpegSizes.isNotEmpty()

    companion object {
        val FALLBACK_ONLY = PortraitBokehCapabilities()
    }
}

data class ResolvedPortraitConfig(
    val backend: PortraitBackend,
    val bokehStrength: Float,
    val extensionStrengthInt: Int,
    val previewSize: CameraSize?,
    val jpegSize: CameraSize?,
    val supportsStrengthControl: Boolean,
)

/**
 * Pure policy resolver choosing between hardware Camera2 [android.hardware.camera2.CameraExtensionSession]
 * (`EXTENSION_BOKEH`) and the real-time OpenGL ES 3.2 bokeh fallback based on mode, HAL support,
 * and surface constraints.
 */
object PortraitCapabilityResolver {

    const val DEFAULT_BOKEH_STRENGTH = 0.65f
    private const val MAX_PREVIEW_WIDTH = 1920
    private const val MAX_PREVIEW_HEIGHT = 1440

    fun resolve(
        mode: CaptureSessionMode,
        capabilities: PortraitBokehCapabilities,
        bokehStrength: Float = DEFAULT_BOKEH_STRENGTH,
        targetAspectRatio: Float = 4f / 3f,
        useSurfaceTexturePreview: Boolean = false,
        forceFallback: Boolean = false,
    ): ResolvedPortraitConfig {
        val clampedStrength = bokehStrength.coerceIn(0f, 1f)
        val extensionStrengthInt = (clampedStrength * 100f).roundToInt().coerceIn(0, 100)

        // Camera2 CameraExtensionSession only supports still + preview (never MediaRecorder video).
        val eligibleForHardwareExtension = mode == CaptureSessionMode.PORTRAIT_PHOTO &&
            !forceFallback &&
            capabilities.canUseHardwareExtensionPhoto

        if (eligibleForHardwareExtension) {
            val previewCandidates = if (useSurfaceTexturePreview) {
                capabilities.extensionSurfaceTextureSizes.ifEmpty { capabilities.extensionPreviewSizes }
            } else {
                capabilities.extensionPreviewSizes.ifEmpty { capabilities.extensionSurfaceTextureSizes }
            }
            val jpegCandidates = capabilities.extensionJpegSizes
            if (previewCandidates.isNotEmpty() && jpegCandidates.isNotEmpty()) {
                val chosenPreview = SizeSelector.chooseOptimalPreviewSize(
                    available = previewCandidates,
                    targetAspectRatio = targetAspectRatio,
                    maxWidth = MAX_PREVIEW_WIDTH,
                    maxHeight = MAX_PREVIEW_HEIGHT,
                )
                val chosenJpeg = SizeSelector.chooseOptimalJpegSize(
                    available = jpegCandidates,
                    targetAspectRatio = targetAspectRatio,
                )
                return ResolvedPortraitConfig(
                    backend = PortraitBackend.HARDWARE_EXTENSION_BOKEH,
                    bokehStrength = clampedStrength,
                    extensionStrengthInt = extensionStrengthInt,
                    previewSize = chosenPreview,
                    jpegSize = chosenJpeg,
                    supportsStrengthControl = capabilities.supportsExtensionStrength,
                )
            }
        }

        return ResolvedPortraitConfig(
            backend = PortraitBackend.GL_BOKEH_FALLBACK,
            bokehStrength = clampedStrength,
            extensionStrengthInt = extensionStrengthInt,
            previewSize = null,
            jpegSize = null,
            supportsStrengthControl = true,
        )
    }
}
