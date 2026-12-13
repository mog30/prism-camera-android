package com.mog30.prismcamera.core.camera.capability

import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import com.mog30.prismcamera.core.camera.request.ProRequestResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortraitCapabilityResolverTest {

    private val hardwareBokehCaps = PortraitBokehCapabilities(
        supportsExtensionBokeh = true,
        supportsExtensionStrength = true,
        extensionPreviewSizes = listOf(
            CameraSize(1920, 1440),
            CameraSize(1920, 1080),
            CameraSize(1280, 960),
        ),
        extensionSurfaceTextureSizes = listOf(
            CameraSize(1440, 1080),
            CameraSize(1280, 720),
        ),
        extensionJpegSizes = listOf(
            CameraSize(4000, 3000),
            CameraSize(3840, 2160),
        ),
        supportsZoomInExtension = true,
        supportsTapFocusInExtension = true,
        supportsFlashInExtension = true,
        estimatedCaptureLatencyMaxMs = 2_500L,
        supportsFaceDetection = true,
        maxFaceCount = 10,
    )

    @Test
    fun `portrait photo selects hardware EXTENSION_BOKEH and matches 4x3 extension sizes`() {
        val resolved = PortraitCapabilityResolver.resolve(
            mode = CaptureSessionMode.PORTRAIT_PHOTO,
            capabilities = hardwareBokehCaps,
            bokehStrength = 0.72f,
            targetAspectRatio = 4f / 3f,
            useSurfaceTexturePreview = false,
        )

        assertEquals(PortraitBackend.HARDWARE_EXTENSION_BOKEH, resolved.backend)
        assertEquals(72, resolved.extensionStrengthInt)
        assertEquals(CameraSize(1920, 1440), resolved.previewSize)
        assertEquals(CameraSize(4000, 3000), resolved.jpegSize)
        assertTrue(resolved.supportsStrengthControl)
    }

    @Test
    fun `portrait photo uses SurfaceTexture extension sizes when GL preview is requested`() {
        val resolved = PortraitCapabilityResolver.resolve(
            mode = CaptureSessionMode.PORTRAIT_PHOTO,
            capabilities = hardwareBokehCaps,
            bokehStrength = 0.5f,
            targetAspectRatio = 4f / 3f,
            useSurfaceTexturePreview = true,
        )

        assertEquals(PortraitBackend.HARDWARE_EXTENSION_BOKEH, resolved.backend)
        assertEquals(CameraSize(1440, 1080), resolved.previewSize)
    }

    @Test
    fun `portrait video always routes to GL bokeh fallback even when HAL supports EXTENSION_BOKEH`() {
        val resolved = PortraitCapabilityResolver.resolve(
            mode = CaptureSessionMode.PORTRAIT_VIDEO,
            capabilities = hardwareBokehCaps,
            bokehStrength = 0.8f,
            targetAspectRatio = 16f / 9f,
        )

        assertEquals(PortraitBackend.GL_BOKEH_FALLBACK, resolved.backend)
        assertEquals(80, resolved.extensionStrengthInt)
        assertNull(resolved.previewSize)
        assertNull(resolved.jpegSize)
        assertTrue(resolved.supportsStrengthControl)
    }

    @Test
    fun `portrait photo falls back to GL bokeh when forced or HAL unsupported`() {
        val forced = PortraitCapabilityResolver.resolve(
            mode = CaptureSessionMode.PORTRAIT_PHOTO,
            capabilities = hardwareBokehCaps,
            bokehStrength = 1.4f,
            forceFallback = true,
        )
        assertEquals(PortraitBackend.GL_BOKEH_FALLBACK, forced.backend)
        assertEquals(1f, forced.bokehStrength, 1e-6f)
        assertEquals(100, forced.extensionStrengthInt)

        val unsupported = PortraitCapabilityResolver.resolve(
            mode = CaptureSessionMode.PORTRAIT_PHOTO,
            capabilities = PortraitBokehCapabilities.FALLBACK_ONLY,
            bokehStrength = -0.2f,
        )
        assertEquals(PortraitBackend.GL_BOKEH_FALLBACK, unsupported.backend)
        assertEquals(0f, unsupported.bokehStrength, 1e-6f)
        assertEquals(0, unsupported.extensionStrengthInt)
    }

    @Test
    fun `pro request resolver handles portrait photo and portrait video cleanly`() {
        val videoCaps = ProCapabilities(
            supportedVideoProfiles = listOf(
                VideoSizeProfile(
                    size = CameraSize(1920, 1080),
                    maxSupportedFps = 30,
                    availableFpsRanges = listOf(30..30, 15..30),
                ),
            ),
        )

        val photoResolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.PORTRAIT_PHOTO,
            settings = ProCameraSettings(isHighResEnabled = true),
            capabilities = videoCaps,
        )
        assertFalse(photoResolved.isVideoMode)
        assertEquals(SensorPixelMode.DEFAULT, photoResolved.captureSensorPixelMode)

        val videoResolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.PORTRAIT_VIDEO,
            settings = ProCameraSettings.AUTO,
            capabilities = videoCaps,
        )
        assertTrue(videoResolved.isVideoMode)
        assertNotNull(videoResolved.targetFpsRange)
        assertEquals(30..30, videoResolved.targetFpsRange)
    }
}
