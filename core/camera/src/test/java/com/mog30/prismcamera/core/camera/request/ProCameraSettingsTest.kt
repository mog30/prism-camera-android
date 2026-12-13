package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.FocusDistanceCalibration
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.VideoSizeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProCameraSettingsTest {

    @Test
    fun coercedTo_clampsManualValuesToHardwareBounds() {
        val photoSizes = listOf(CameraSize(4000, 3000), CameraSize(1920, 1440))
        val video4k = CameraSize(3840, 2160)
        val caps = ProCapabilities(
            supportsManualSensor = true,
            supportsManualPostProcessing = true,
            isoRange = 50..3200,
            exposureTimeRangeNs = 100_000L..1_000_000_000L,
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
            ),
        )

        val settings = ProCameraSettings(
            iso = 12_800,
            exposureTimeNs = 5_000_000_000L,
            exposureCompensationIndex = 20,
            focusDistanceDiopters = 15f,
            whiteBalanceKelvin = 15_000,
            photoResolution = CameraSize(8000, 6000), // unsupported
            videoResolution = video4k,
            videoTargetFps = 120, // above 60 -> snaps to 60
        )

        val coerced = settings.coercedTo(caps, photoSizes)

        assertEquals(3200, coerced.iso)
        assertEquals(1_000_000_000L, coerced.exposureTimeNs)
        assertEquals(12, coerced.exposureCompensationIndex)
        assertEquals(10f, coerced.focusDistanceDiopters)
        assertEquals(ColorTemperatureConverter.MAX_KELVIN, coerced.whiteBalanceKelvin)
        assertNull(coerced.photoResolution)
        assertEquals(video4k, coerced.videoResolution)
        assertEquals(60, coerced.videoTargetFps)
    }

    @Test
    fun coercedTo_clearsUnsupportedManualControlsOnFixedFocusLens() {
        val limitedCaps = ProCapabilities(
            supportsManualSensor = false,
            supportsManualPostProcessing = false,
            supportsManualFocus = false,
            supportsManualWhiteBalance = false,
        )

        val settings = ProCameraSettings(
            iso = 400,
            exposureTimeNs = 10_000_000L,
            focusDistanceDiopters = 2f,
            whiteBalanceKelvin = 5000,
        )

        val coerced = settings.coercedTo(limitedCaps, emptyList())
        assertNull(coerced.iso)
        assertNull(coerced.exposureTimeNs)
        assertNull(coerced.focusDistanceDiopters)
        assertNull(coerced.whiteBalanceKelvin)
    }

    @Test
    fun proValueFormatter_formatsShutterIsoEvKelvinFocus() {
        assertEquals("1/1000s", ProValueFormatter.formatShutterSpeed(1_000_000L))
        assertEquals("1/60s", ProValueFormatter.formatShutterSpeed(16_666_667L))
        assertEquals("0.5s", ProValueFormatter.formatShutterSpeed(500_000_000L))
        assertEquals("2s", ProValueFormatter.formatShutterSpeed(2_000_000_000L))
        assertEquals("ISO 800", ProValueFormatter.formatIso(800))
        assertEquals("+1.0 EV", ProValueFormatter.formatEv(3, 1f / 3f))
        assertEquals("0.0 EV", ProValueFormatter.formatEv(0, 1f / 3f))
        assertEquals("5600K", ProValueFormatter.formatKelvin(5600))
        assertEquals("∞", ProValueFormatter.formatFocusDiopters(0f))
        assertEquals("2.0m", ProValueFormatter.formatFocusDiopters(0.5f))
        assertEquals("20cm", ProValueFormatter.formatFocusDiopters(5f))
    }
}
