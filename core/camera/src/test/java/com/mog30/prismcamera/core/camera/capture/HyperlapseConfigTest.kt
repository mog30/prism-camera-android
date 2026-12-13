package com.mog30.prismcamera.core.camera.capture

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HardwareLevel
import com.mog30.prismcamera.core.camera.capability.HyperlapseSettings
import com.mog30.prismcamera.core.camera.capability.HyperlapseSpeed
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.LogicalCameraInfo
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.VideoSizeProfile
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import com.mog30.prismcamera.core.camera.request.ProRequestResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HyperlapseConfigTest {

    @Test
    fun `hyperlapse speed computes exact capture rates and compressed output durations`() {
        assertEquals(7.5, HyperlapseSpeed.X4.captureRateFps(30), 1e-6)
        assertEquals(3.75, HyperlapseSpeed.X8.captureRateFps(30), 1e-6)
        assertEquals(1.875, HyperlapseSpeed.X16.captureRateFps(30), 1e-6)
        assertEquals(1.0, HyperlapseSpeed.X30.captureRateFps(30), 1e-6)

        assertEquals(10_000L, HyperlapseSpeed.X8.outputDurationMs(80_000L))
        assertEquals(2_000L, HyperlapseSpeed.X30.outputDurationMs(60_000L))
    }

    @Test
    fun `buildHyperlapseSpec produces muted 30fps timeline with HAL video size and capture rate`() {
        val fhd = CameraSize(1920, 1080)
        val caps = ProCapabilities(
            supportedVideoProfiles = listOf(
                VideoSizeProfile(
                    size = fhd,
                    maxSupportedFps = 60,
                    availableFpsRanges = listOf(30..30, 60..60),
                ),
            ),
        )
        val lens = PhysicalLensInfo(
            physicalCameraId = "0",
            logicalCameraId = "0",
            isDirectOpenable = true,
            facing = LensFacing.BACK,
            focalLengthMm = 4.5f,
            equivalent35mmFocalLengthMm = 26f,
            zoomFactor = 1f,
            zoomLabel = "1x",
            aperture = 1.8f,
            sensorOrientation = 90,
            minFocusDistanceDiopters = 10f,
            supportedPreviewSizes = listOf(fhd),
            supportedJpegSizes = listOf(CameraSize(4000, 3000)),
            supportsManualSensor = true,
            supportsRaw = true,
            supportsUltraHighResolution = false,
            proCapabilities = caps,
        )
        val logical = LogicalCameraInfo(
            cameraId = "0",
            facing = LensFacing.BACK,
            hardwareLevel = HardwareLevel.FULL,
            isLogicalMultiCamera = false,
            sensorOrientation = 90,
            zoomRatioRange = 1f..10f,
            supportedPreviewSizes = listOf(fhd),
            supportedJpegSizes = listOf(CameraSize(4000, 3000)),
            supportedAeFpsRanges = listOf(30..30),
            physicalLenses = listOf(lens),
            defaultLens = lens,
            proCapabilities = caps,
        )

        val spec = VideoRecordingConfigCalculator.buildHyperlapseSpec(
            logicalCamera = logical,
            hyperlapseSettings = HyperlapseSettings(speed = HyperlapseSpeed.X16, stabilizeTrajectory = true),
            deviceClockwiseDegrees = 0,
        )

        assertNotNull(spec)
        assertEquals(fhd, spec!!.size)
        assertEquals(30, spec.playbackFps)
        assertEquals(1.875, spec.hyperlapseCaptureFps!!, 1e-6)
        assertEquals(16, spec.hyperlapseSpeedMultiplier)
        assertEquals("16x", spec.slowdownLabel)
        assertFalse(spec.recordAudio)
        assertFalse(spec.isSlowMotion)

        // ProRequestResolver disables conflicting HAL EIS when trajectory stabilization is ON.
        val stabilizedParams = ProRequestResolver.resolve(
            mode = CaptureSessionMode.HYPERLAPSE,
            settings = ProCameraSettings.AUTO,
            capabilities = caps,
            isSuperSteadyEnabled = true,
        )
        assertTrue(stabilizedParams.isVideoMode)
        assertTrue(stabilizedParams.disableHalEis)
    }
}
