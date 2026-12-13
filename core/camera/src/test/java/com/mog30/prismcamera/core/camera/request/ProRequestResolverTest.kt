package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.FocusDistanceCalibration
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.ResolvedSlowMotionConfig
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionRatio
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities
import com.mog30.prismcamera.core.camera.capability.VideoSizeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProRequestResolverTest {

    private val video4k = CameraSize(3840, 2160)
    private val video1080p = CameraSize(1920, 1080)

    private val fullCaps = ProCapabilities(
        supportsManualSensor = true,
        supportsManualPostProcessing = true,
        isoRange = 50..6400,
        exposureTimeRangeNs = 100_000L..10_000_000_000L,
        aeCompensationRange = -12..12,
        aeCompensationStepEv = 1f / 3f,
        minFocusDistanceDiopters = 10f,
        focusDistanceCalibration = FocusDistanceCalibration.CALIBRATED,
        supportsManualFocus = true,
        supportsManualWhiteBalance = true,
        supportedVideoProfiles = listOf(
            VideoSizeProfile(
                size = video4k,
                maxSupportedFps = 60,
                availableFpsRanges = listOf(24..24, 30..30, 60..60),
            ),
            VideoSizeProfile(
                size = video1080p,
                maxSupportedFps = 60,
                availableFpsRanges = listOf(24..24, 30..30, 60..60),
            ),
        ),
    )

    @Test
    fun resolve_autoPhotoIgnoresAllProOverrides() {
        val settings = ProCameraSettings(
            iso = 800,
            exposureTimeNs = 10_000_000L,
            exposureCompensationIndex = 6,
            focusDistanceDiopters = 3f,
            whiteBalanceKelvin = 3_200,
            videoTargetFps = 60,
        )

        val resolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.AUTO_PHOTO,
            settings = settings,
            capabilities = fullCaps,
        )

        assertEquals(ResolvedCaptureParams.AUTO, resolved)
    }

    @Test
    fun resolve_proPhotoAutoExposureKeepsEvCompensation() {
        val settings = ProCameraSettings(
            exposureCompensationIndex = 6,
            focusDistanceDiopters = 2.5f,
            whiteBalanceKelvin = 6_500,
        )

        val resolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.PRO_PHOTO,
            settings = settings,
            capabilities = fullCaps,
        )

        assertFalse(resolved.useManualAe)
        assertEquals(6, resolved.exposureCompensationIndex)
        assertTrue(resolved.useManualFocus)
        assertEquals(2.5f, resolved.manualFocusDistanceDiopters!!, 0.001f)
        assertTrue(resolved.useManualWhiteBalance)
        assertNotNull(resolved.whiteBalanceGains)
        assertNull(resolved.targetFpsRange)
    }

    @Test
    fun resolve_manualIsoWithAutoShutterSeedsShutterFromTelemetryAndZeroesEv() {
        val settings = ProCameraSettings(
            iso = 400,
            exposureTimeNs = null,
            exposureCompensationIndex = 9,
        )
        val telemetry = LiveCameraTelemetry(
            iso = 100,
            exposureTimeNs = 8_000_000L,
        )

        val resolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.PRO_PHOTO,
            settings = settings,
            capabilities = fullCaps,
            telemetry = telemetry,
        )

        assertTrue(resolved.useManualAe)
        assertEquals(400, resolved.manualIso)
        assertEquals(8_000_000L, resolved.manualExposureTimeNs)
        assertEquals(0, resolved.exposureCompensationIndex)
    }

    @Test
    fun resolve_proVideoCapsFallbackExposureToTargetFpsAndResolvesFixedFpsRange() {
        val settings = ProCameraSettings(
            iso = 800,
            exposureTimeNs = null,
            videoResolution = video4k,
            videoTargetFps = 60,
        )
        // Telemetry had a slow 1/15s shutter before entering 60fps video -> must cap to <= 1/60s.
        val slowTelemetry = LiveCameraTelemetry(
            iso = 200,
            exposureTimeNs = 66_666_667L,
        )

        val resolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.PRO_VIDEO,
            settings = settings,
            capabilities = fullCaps,
            telemetry = slowTelemetry,
        )

        assertTrue(resolved.isVideoMode)
        assertEquals(60..60, resolved.targetFpsRange)
        assertTrue(resolved.useManualAe)
        assertEquals(800, resolved.manualIso)
        assertTrue(
            "Fallback exposure must be capped to <= 1/60s",
            resolved.manualExposureTimeNs!! <= 1_000_000_000L / 60L,
        )
    }

    @Test
    fun resolve_highResPhotoUsesDefaultPreviewAndMaximumResolutionCapture() {
        val highResCaps = UltraHighResCapabilities(
            isSupported = true,
            maxResJpegSizes = listOf(CameraSize(8160, 6144)),
        )
        val settings = ProCameraSettings(isHighResEnabled = true)

        val autoResolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.AUTO_PHOTO,
            settings = settings,
            capabilities = fullCaps,
            ultraHighRes = highResCaps,
        )
        assertEquals(SensorPixelMode.DEFAULT, autoResolved.previewSensorPixelMode)
        assertEquals(SensorPixelMode.MAXIMUM_RESOLUTION, autoResolved.captureSensorPixelMode)

        val proResolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.PRO_PHOTO,
            settings = settings,
            capabilities = fullCaps,
            ultraHighRes = highResCaps,
        )
        assertEquals(SensorPixelMode.DEFAULT, proResolved.previewSensorPixelMode)
        assertEquals(SensorPixelMode.MAXIMUM_RESOLUTION, proResolved.captureSensorPixelMode)
    }

    @Test
    fun resolve_highResVideoUsesMaximumResolutionForPreviewAndRecordAndMaxResFps() {
        val size8k = CameraSize(7680, 4320)
        val highResCaps = UltraHighResCapabilities(
            isSupported = true,
            maxResVideoProfiles = listOf(
                VideoSizeProfile(size8k, 30, listOf(24..24, 30..30)),
            ),
        )
        val settings = ProCameraSettings(
            isHighResEnabled = true,
            videoResolution = size8k,
            videoTargetFps = 24,
        )

        val resolved = ProRequestResolver.resolve(
            mode = CaptureSessionMode.PRO_VIDEO,
            settings = settings,
            capabilities = fullCaps,
            ultraHighRes = highResCaps,
        )
        assertEquals(SensorPixelMode.MAXIMUM_RESOLUTION, resolved.previewSensorPixelMode)
        assertEquals(SensorPixelMode.MAXIMUM_RESOLUTION, resolved.captureSensorPixelMode)
        assertEquals(24..24, resolved.targetFpsRange)
    }

    @Test
    fun resolve_slowMotionSwitchesBetweenPreviewAndRecordHighSpeedFpsRanges() {
        val slowMoConfig = ResolvedSlowMotionConfig(
            size = CameraSize(1280, 720),
            captureFps = 240,
            playbackFps = 30,
            previewFpsRange = 30..240,
            recordFpsRange = 240..240,
            ratio = SlowMotionRatio.EIGHTH_X,
        )

        val idle = ProRequestResolver.resolve(
            mode = CaptureSessionMode.SLOW_MOTION,
            settings = ProCameraSettings(iso = 800, whiteBalanceKelvin = 3200),
            capabilities = fullCaps,
            slowMotionConfig = slowMoConfig,
            isRecordingActive = false,
        )
        assertTrue(idle.isHighSpeedMode)
        assertTrue(idle.isVideoMode)
        assertFalse(idle.useManualAe)
        assertFalse(idle.useManualWhiteBalance)
        assertEquals(30..240, idle.targetFpsRange)

        val recording = ProRequestResolver.resolve(
            mode = CaptureSessionMode.SLOW_MOTION,
            settings = ProCameraSettings.AUTO,
            capabilities = fullCaps,
            slowMotionConfig = slowMoConfig,
            isRecordingActive = true,
        )
        assertTrue(recording.isHighSpeedMode)
        assertEquals(240..240, recording.targetFpsRange)
    }
}
