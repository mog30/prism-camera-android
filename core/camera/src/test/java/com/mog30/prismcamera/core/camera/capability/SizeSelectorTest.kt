package com.mog30.prismcamera.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Test

class SizeSelectorTest {

    @Test
    fun chooseOptimalPreviewSize_picksLargestMatchingRatioWithinBounds() {
        val sizes = listOf(
            CameraSize(4000, 3000),
            CameraSize(1920, 1440),
            CameraSize(1920, 1080),
            CameraSize(1440, 1080),
            CameraSize(1280, 720),
        )

        val chosen = SizeSelector.chooseOptimalPreviewSize(
            available = sizes,
            targetAspectRatio = 4f / 3f,
            maxWidth = 1920,
            maxHeight = 1440,
        )

        assertEquals(CameraSize(1920, 1440), chosen)
    }

    @Test
    fun chooseOptimalPreviewSize_handlesPortraitTargetRatio() {
        val sizes = listOf(
            CameraSize(1920, 1080),
            CameraSize(1440, 1080),
            CameraSize(1280, 720),
        )

        val chosen = SizeSelector.chooseOptimalPreviewSize(
            available = sizes,
            targetAspectRatio = 3f / 4f,
            maxWidth = 1920,
            maxHeight = 1440,
        )

        assertEquals(CameraSize(1440, 1080), chosen)
    }

    @Test
    fun chooseOptimalJpegSize_picksHighestResolutionMatchingAspectRatio() {
        val sizes = listOf(
            CameraSize(4080, 3072),
            CameraSize(4080, 2296),
            CameraSize(2040, 1536),
        )

        val chosen = SizeSelector.chooseOptimalJpegSize(
            available = sizes,
            targetAspectRatio = 4f / 3f,
        )

        assertEquals(CameraSize(4080, 3072), chosen)
    }

    @Test
    fun computeEquivalent35mmFocalLength_computesExpectedSmartphoneWideValue() {
        // 6.8mm lens on ~9.8 x 7.35mm sensor (diagonal ~12.25mm) -> ~24.0mm full-frame equivalent.
        val eq35 = SizeSelector.computeEquivalent35mmFocalLength(
            focalLengthMm = 6.8f,
            sensorWidthMm = 9.8f,
            sensorHeightMm = 7.35f,
        )
        assertEquals(24.0f, eq35, 0.2f)
    }

    @Test
    fun formatZoomLabel_formatsIntegersAndDecimalsCleanly() {
        assertEquals("0.6x", SizeSelector.formatZoomLabel(0.58f))
        assertEquals("1x", SizeSelector.formatZoomLabel(1.0f))
        assertEquals("2x", SizeSelector.formatZoomLabel(2.02f))
        assertEquals("3.2x", SizeSelector.formatZoomLabel(3.21f))
        assertEquals("5x", SizeSelector.formatZoomLabel(5.0f))
    }

    @Test
    fun normalizeLensZoomFactors_assignsExpectedRelativePresetsAndSortsAscending() {
        val tele = stubLens(id = "4", eq35mm = 120f)
        val ultrawide = stubLens(id = "2", eq35mm = 14.4f)
        val main = stubLens(id = "3", eq35mm = 24f)

        val normalized = normalizeLensZoomFactors(listOf(tele, ultrawide, main))

        assertEquals(listOf("2", "3", "4"), normalized.map { it.physicalCameraId })
        assertEquals(listOf("0.6x", "1x", "5x"), normalized.map { it.zoomLabel })
        assertEquals(0.6f, normalized[0].zoomFactor, 0.01f)
        assertEquals(1.0f, normalized[1].zoomFactor, 0.01f)
        assertEquals(5.0f, normalized[2].zoomFactor, 0.01f)
    }

    private fun stubLens(id: String, eq35mm: Float) = PhysicalLensInfo(
        physicalCameraId = id,
        logicalCameraId = "0",
        isDirectOpenable = false,
        facing = LensFacing.BACK,
        focalLengthMm = 5f,
        equivalent35mmFocalLengthMm = eq35mm,
        zoomFactor = 1f,
        zoomLabel = "1x",
        aperture = 1.8f,
        sensorOrientation = 90,
        minFocusDistanceDiopters = 10f,
        supportedPreviewSizes = listOf(CameraSize(1920, 1440)),
        supportedJpegSizes = listOf(CameraSize(4000, 3000)),
        supportsManualSensor = true,
        supportsRaw = true,
        supportsUltraHighResolution = false,
    )
}
