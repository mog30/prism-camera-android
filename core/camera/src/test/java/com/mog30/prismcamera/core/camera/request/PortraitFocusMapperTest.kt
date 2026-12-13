package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.LensFacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortraitFocusMapperTest {

    @Test
    fun `sensor face bounds project inversely to metering coordinates across rotations and facings`() {
        val activeW = 4000
        val activeH = 3000
        val tapX = 0.30f
        val tapY = 0.40f

        for (facing in listOf(LensFacing.BACK, LensFacing.FRONT)) {
            for (rotation in listOf(0, 90, 180, 270)) {
                val sensorRect = MeteringRegionCalculator.computeMeteringRect(
                    normalizedX = tapX,
                    normalizedY = tapY,
                    activeArrayWidth = activeW,
                    activeArrayHeight = activeH,
                    sensorOrientationDegrees = rotation,
                    facing = facing,
                    zoomRatio = 1.5f,
                    regionFraction = 0.20f,
                )

                val projected = PortraitFocusMapper.fromSensorFaceBounds(
                    faceRect = sensorRect,
                    activeArrayWidth = activeW,
                    activeArrayHeight = activeH,
                    sensorOrientationDegrees = rotation,
                    facing = facing,
                    zoomRatio = 1.5f,
                )

                assertTrue(projected.hasDetectedFace)
                assertEquals(
                    "centerX mismatch for facing=$facing rot=$rotation",
                    tapX,
                    projected.centerX,
                    0.03f,
                )
                // PortraitFocusMapper applies a subtle downward shoulder bias (+12% of face height).
                assertTrue(
                    "centerY should sit near tapY with slight downward shoulder bias (facing=$facing rot=$rotation, got ${projected.centerY})",
                    projected.centerY in (tapY - 0.03f)..(tapY + 0.08f),
                )
            }
        }
    }

    @Test
    fun `smoothTowards converges smoothly from current mask to target`() {
        val start = PortraitFocusMask(centerX = 0.2f, centerY = 0.2f, radiusX = 0.2f, radiusY = 0.2f)
        val target = PortraitFocusMask(
            centerX = 0.8f,
            centerY = 0.6f,
            radiusX = 0.3f,
            radiusY = 0.4f,
            hasDetectedFace = true,
        )

        val step1 = PortraitFocusMapper.smoothTowards(start, target, alpha = 0.5f)
        assertEquals(0.5f, step1.centerX, 1e-5f)
        assertEquals(0.4f, step1.centerY, 1e-5f)
        assertEquals(0.25f, step1.radiusX, 1e-5f)
        assertEquals(0.30f, step1.radiusY, 1e-5f)
        assertTrue(step1.hasDetectedFace)
    }

    @Test
    fun `fromTapPoint clamps edge taps inside safe bounds`() {
        val edge = PortraitFocusMapper.fromTapPoint(normalizedX = -0.5f, normalizedY = 1.5f)
        assertEquals(0.08f, edge.centerX, 1e-5f)
        assertEquals(0.92f, edge.centerY, 1e-5f)
        assertFalse(edge.hasDetectedFace)
    }
}
