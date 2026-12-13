package com.mog30.prismcamera.core.camera.capture

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HardwareLevel
import com.mog30.prismcamera.core.camera.capability.HighSpeedCapabilities
import com.mog30.prismcamera.core.camera.capability.HighSpeedFilter
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.LogicalCameraInfo
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionFpsMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionRatio
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities
import com.mog30.prismcamera.core.camera.capability.VideoSizeProfile
import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoRecordingConfigTest {

    @Test
    fun selectCodec_usesH264UpTo4KAndHevcAbove4K() {
        assertEquals(VideoCodec.H264, VideoRecordingConfigCalculator.selectCodec(CameraSize(1920, 1080)))
        assertEquals(VideoCodec.H264, VideoRecordingConfigCalculator.selectCodec(CameraSize(3840, 2160)))
        assertEquals(VideoCodec.HEVC, VideoRecordingConfigCalculator.selectCodec(CameraSize(7680, 4320)))
    }

    @Test
    fun computeBitrateBps_scalesProBitrateWithResolutionAndFps() {
        val fhd30 = VideoRecordingConfigCalculator.computeBitrateBps(
            CameraSize(1920, 1080),
            30,
            VideoCodec.H264,
        )
        val fhd60 = VideoRecordingConfigCalculator.computeBitrateBps(
            CameraSize(1920, 1080),
            60,
            VideoCodec.H264,
        )
        val uhd60 = VideoRecordingConfigCalculator.computeBitrateBps(
            CameraSize(3840, 2160),
            60,
            VideoCodec.H264,
        )

        assertTrue(fhd30 in 8_000_000..15_000_000)
        assertTrue(fhd60 > fhd30)
        assertTrue(uhd60 > fhd60)
        assertTrue(uhd60 <= 120_000_000)
    }

    @Test
    fun buildSpec_respectsSelectedResolutionFpsOrientationAndAudio() {
        val uhd = CameraSize(3840, 2160)
        val fhd = CameraSize(1920, 1080)
        val logical = stubLogicalCamera(
            profiles = listOf(
                VideoSizeProfile(uhd, 60, listOf(24..24, 30..30, 60..60)),
                VideoSizeProfile(fhd, 60, listOf(24..24, 30..30, 60..60)),
            ),
        )

        val spec = VideoRecordingConfigCalculator.buildSpec(
            logicalCamera = logical,
            proSettings = ProCameraSettings(videoResolution = uhd, videoTargetFps = 60),
            deviceClockwiseDegrees = 270, // Landscape left-side-up -> 0° hint for 90° back sensor
            recordAudio = false,
        )

        assertNotNull(spec)
        assertEquals(uhd, spec!!.size)
        assertEquals(60, spec.targetFps)
        assertEquals(VideoCodec.H264, spec.codec)
        assertEquals(0, spec.orientationHintDegrees)
        assertFalse(spec.recordAudio)
    }

    @Test
    fun buildSpec_returnsNullWhenHalReportsNoVideoProfiles() {
        val logical = stubLogicalCamera(profiles = emptyList())
        val spec = VideoRecordingConfigCalculator.buildSpec(
            logicalCamera = logical,
            proSettings = ProCameraSettings.AUTO,
            deviceClockwiseDegrees = 0,
            recordAudio = true,
        )
        assertNull(spec)
    }

    @Test
    fun buildSpec_usesMaxResolutionVideoProfileAndHevcWhenHighResEnabled() {
        val size8k = CameraSize(7680, 4320)
        val logical = stubLogicalCamera(
            profiles = listOf(VideoSizeProfile(CameraSize(3840, 2160), 60, listOf(30..30, 60..60))),
            ultraHighRes = UltraHighResCapabilities(
                isSupported = true,
                maxResVideoProfiles = listOf(VideoSizeProfile(size8k, 30, listOf(24..24, 30..30))),
            ),
        )

        val spec = VideoRecordingConfigCalculator.buildSpec(
            logicalCamera = logical,
            proSettings = ProCameraSettings(isHighResEnabled = true, videoResolution = size8k, videoTargetFps = 30),
            deviceClockwiseDegrees = 0,
            recordAudio = true,
        )

        assertNotNull(spec)
        assertEquals(size8k, spec!!.size)
        assertEquals(30, spec.targetFps)
        assertEquals(VideoCodec.HEVC, spec.codec)
        assertEquals(SensorPixelMode.MAXIMUM_RESOLUTION, spec.sensorPixelMode)
    }

    @Test
    fun buildSlowMotionSpec_configuresEighthXWithoutAudioAndWithPlaybackSlowdown() {
        val fhd = CameraSize(1920, 1080)
        val hd = CameraSize(1280, 720)
        val hsCaps = HighSpeedCapabilities(
            isSupported = true,
            profiles = HighSpeedFilter.buildProfiles(
                listOf(
                    fhd to listOf(30..120, 120..120),
                    hd to listOf(30..240, 240..240),
                ),
            ),
        )
        val logical = stubLogicalCamera(profiles = emptyList(), highSpeed = hsCaps)

        val spec = VideoRecordingConfigCalculator.buildSlowMotionSpec(
            logicalCamera = logical,
            slowMotionSettings = SlowMotionSettings(
                ratio = SlowMotionRatio.EIGHTH_X,
                fpsMode = SlowMotionFpsMode.AUTO,
            ),
            deviceClockwiseDegrees = 0,
        )

        assertNotNull(spec)
        assertEquals(hd, spec!!.size)
        assertEquals(240, spec.targetFps)
        assertEquals(30, spec.playbackFps)
        assertTrue(spec.isSlowMotion)
        assertFalse(spec.recordAudio)
        assertEquals("1/8x", spec.slowdownLabel)
    }

    private fun stubLogicalCamera(
        profiles: List<VideoSizeProfile>,
        ultraHighRes: UltraHighResCapabilities = UltraHighResCapabilities.UNSUPPORTED,
        highSpeed: HighSpeedCapabilities = HighSpeedCapabilities.UNSUPPORTED,
    ): LogicalCameraInfo {
        val lens = PhysicalLensInfo(
            physicalCameraId = "0",
            logicalCameraId = "0",
            isDirectOpenable = true,
            facing = LensFacing.BACK,
            focalLengthMm = 6.8f,
            equivalent35mmFocalLengthMm = 24f,
            zoomFactor = 1f,
            zoomLabel = "1x",
            aperture = 1.8f,
            sensorOrientation = 90,
            minFocusDistanceDiopters = 10f,
            supportedPreviewSizes = listOf(CameraSize(1920, 1080)),
            supportedJpegSizes = listOf(CameraSize(4000, 3000)),
            supportsManualSensor = true,
            supportsRaw = true,
            supportsUltraHighResolution = false,
        )
        return LogicalCameraInfo(
            cameraId = "0",
            facing = LensFacing.BACK,
            hardwareLevel = HardwareLevel.FULL,
            isLogicalMultiCamera = false,
            sensorOrientation = 90,
            zoomRatioRange = 1f..10f,
            supportedPreviewSizes = listOf(CameraSize(1920, 1080)),
            supportedJpegSizes = listOf(CameraSize(4000, 3000)),
            supportedAeFpsRanges = listOf(24..24, 30..30, 60..60),
            physicalLenses = listOf(lens),
            defaultLens = lens,
            proCapabilities = ProCapabilities(supportedVideoProfiles = profiles),
            ultraHighResCapabilities = ultraHighRes,
            highSpeedCapabilities = highSpeed,
        )
    }
}
