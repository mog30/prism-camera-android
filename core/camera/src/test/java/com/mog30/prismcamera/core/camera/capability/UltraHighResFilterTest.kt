package com.mog30.prismcamera.core.camera.capability

import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraHighResFilterTest {

    @Test
    fun formatRoundedMegapixelBadge_computesRealSensorMegapixelsWithoutHardcoding() {
        assertEquals("50 MP", UltraHighResFilter.formatRoundedMegapixelBadge(CameraSize(8160, 6144)))
        assertEquals("48 MP", UltraHighResFilter.formatRoundedMegapixelBadge(CameraSize(8000, 6000)))
        assertEquals("108 MP", UltraHighResFilter.formatRoundedMegapixelBadge(CameraSize(12000, 9000)))
        assertEquals("200 MP", UltraHighResFilter.formatRoundedMegapixelBadge(CameraSize(16320, 12240)))
    }

    @Test
    fun effectiveCapabilities_resolvesPhysicalOnlyHighResWithPinningFlag() {
        val maxRes50Mp = UltraHighResCapabilities(
            isSupported = true,
            maxResJpegSizes = listOf(CameraSize(8160, 6144)),
            maxResActiveArraySize = CameraSize(8160, 6144),
        )
        val ultrawide = stubLens(id = "2", zoom = 0.6f, ultraHighRes = UltraHighResCapabilities.UNSUPPORTED)
        val main1x = stubLens(id = "3", zoom = 1.0f, ultraHighRes = maxRes50Mp)
        val logical = stubLogical(
            id = "0",
            lenses = listOf(ultrawide, main1x),
            defaultLens = main1x,
            logicalUltraHighRes = UltraHighResCapabilities.UNSUPPORTED,
        )

        val mainEffective = UltraHighResFilter.effectiveCapabilities(logical, main1x)
        assertTrue(mainEffective.supportsHighResPhoto)
        assertTrue(mainEffective.requiresPhysicalPinning)
        assertEquals("50 MP", mainEffective.primaryPhotoBadgeLabel)

        val ultrawideEffective = UltraHighResFilter.effectiveCapabilities(logical, ultrawide)
        assertFalse(ultrawideEffective.isSupported)
    }

    @Test
    fun effectiveCapabilities_usesLogicalHighResOnlyForDefaultMainLens() {
        val logicalHighRes = UltraHighResCapabilities(
            isSupported = true,
            maxResJpegSizes = listOf(CameraSize(8160, 6144)),
        )
        val ultrawide = stubLens(id = "2", zoom = 0.6f, ultraHighRes = UltraHighResCapabilities.UNSUPPORTED)
        val main1x = stubLens(id = "3", zoom = 1.0f, ultraHighRes = UltraHighResCapabilities.UNSUPPORTED)
        val logical = stubLogical(
            id = "0",
            lenses = listOf(ultrawide, main1x),
            defaultLens = main1x,
            logicalUltraHighRes = logicalHighRes,
        )

        val mainEffective = UltraHighResFilter.effectiveCapabilities(logical, main1x)
        assertTrue(mainEffective.supportsHighResPhoto)
        assertFalse(mainEffective.requiresPhysicalPinning)

        val ultrawideEffective = UltraHighResFilter.effectiveCapabilities(logical, ultrawide)
        assertFalse(ultrawideEffective.isSupported)
    }

    @Test
    fun proCameraSettingsCoercedTo_validatesHighResPhotoAndVideoAndResetsWhenUnsupported() {
        val size50Mp = CameraSize(8160, 6144)
        val size8k = CameraSize(7680, 4320)
        val highResCaps = UltraHighResCapabilities(
            isSupported = true,
            maxResJpegSizes = listOf(size50Mp),
            maxResVideoProfiles = listOf(
                VideoSizeProfile(size8k, 30, listOf(24..24, 30..30)),
            ),
        )

        val photoSettings = ProCameraSettings(
            isHighResEnabled = true,
            photoResolution = size50Mp,
        ).coercedTo(
            capabilities = ProCapabilities.EMPTY,
            availablePhotoSizes = listOf(CameraSize(4080, 3072)),
            ultraHighRes = highResCaps,
            isVideoMode = false,
        )
        assertTrue(photoSettings.isHighResEnabled)
        assertEquals(size50Mp, photoSettings.photoResolution)

        val videoSettings = ProCameraSettings(
            isHighResEnabled = true,
            videoResolution = size8k,
            videoTargetFps = 60, // capped to 30 by 8K profile
        ).coercedTo(
            capabilities = ProCapabilities.EMPTY,
            availablePhotoSizes = emptyList(),
            ultraHighRes = highResCaps,
            isVideoMode = true,
        )
        assertTrue(videoSettings.isHighResEnabled)
        assertEquals(size8k, videoSettings.videoResolution)
        assertEquals(30, videoSettings.videoTargetFps)

        val switchedToUnsupportedLens = photoSettings.coercedTo(
            capabilities = ProCapabilities.EMPTY,
            availablePhotoSizes = listOf(CameraSize(4000, 3000)),
            ultraHighRes = UltraHighResCapabilities.UNSUPPORTED,
            isVideoMode = false,
        )
        assertFalse(switchedToUnsupportedLens.isHighResEnabled)
        assertNull(switchedToUnsupportedLens.photoResolution)
    }

    private fun stubLens(
        id: String,
        zoom: Float,
        ultraHighRes: UltraHighResCapabilities,
    ) = PhysicalLensInfo(
        physicalCameraId = id,
        logicalCameraId = "0",
        isDirectOpenable = false,
        facing = LensFacing.BACK,
        focalLengthMm = 6.8f,
        equivalent35mmFocalLengthMm = 24f * zoom,
        zoomFactor = zoom,
        zoomLabel = "${zoom}x",
        aperture = 1.8f,
        sensorOrientation = 90,
        minFocusDistanceDiopters = 10f,
        supportedPreviewSizes = listOf(CameraSize(1920, 1440)),
        supportedJpegSizes = listOf(CameraSize(4080, 3072)),
        supportsManualSensor = true,
        supportsRaw = true,
        supportsUltraHighResolution = ultraHighRes.isSupported,
        ultraHighResCapabilities = ultraHighRes,
    )

    private fun stubLogical(
        id: String,
        lenses: List<PhysicalLensInfo>,
        defaultLens: PhysicalLensInfo,
        logicalUltraHighRes: UltraHighResCapabilities,
    ) = LogicalCameraInfo(
        cameraId = id,
        facing = LensFacing.BACK,
        hardwareLevel = HardwareLevel.FULL,
        isLogicalMultiCamera = lenses.size > 1,
        sensorOrientation = 90,
        zoomRatioRange = 0.6f..10f,
        supportedPreviewSizes = listOf(CameraSize(1920, 1440)),
        supportedJpegSizes = listOf(CameraSize(4080, 3072)),
        supportedAeFpsRanges = listOf(24..24, 30..30, 60..60),
        physicalLenses = lenses,
        defaultLens = defaultLens,
        ultraHighResCapabilities = logicalUltraHighRes,
    )
}
