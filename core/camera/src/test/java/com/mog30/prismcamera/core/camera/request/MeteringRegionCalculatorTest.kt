package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.LensFacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeteringRegionCalculatorTest {

    @Test
    fun computeMeteringRect_centerTapProducesCenteredSquare() {
        val rect = MeteringRegionCalculator.computeMeteringRect(
            normalizedX = 0.5f,
            normalizedY = 0.5f,
            activeArrayWidth = 4000,
            activeArrayHeight = 3000,
            sensorOrientationDegrees = 90,
            facing = LensFacing.BACK,
            zoomRatio = 1f,
        )

        val centerX = (rect.left + rect.right) / 2
        val centerY = (rect.top + rect.bottom) / 2
        assertEquals(2000, centerX)
        assertEquals(1500, centerY)
        assertTrue(rect.width > 0 && rect.height > 0)
    }

    @Test
    fun computeMeteringRect_cornersStayClampedWithinActiveArray() {
        val rect = MeteringRegionCalculator.computeMeteringRect(
            normalizedX = 0f,
            normalizedY = 0f,
            activeArrayWidth = 4000,
            activeArrayHeight = 3000,
            sensorOrientationDegrees = 90,
            facing = LensFacing.BACK,
            zoomRatio = 1f,
        )

        assertTrue(rect.left >= 0)
        assertTrue(rect.top >= 0)
        assertTrue(rect.right <= 4000)
        assertTrue(rect.bottom <= 3000)
        assertTrue(rect.width > 0 && rect.height > 0)
    }

    @Test
    fun computeMeteringRect_zoomRatioShrinksRegionAroundCenter() {
        val rect1x = MeteringRegionCalculator.computeMeteringRect(
            normalizedX = 0.5f,
            normalizedY = 0.5f,
            activeArrayWidth = 4000,
            activeArrayHeight = 3000,
            sensorOrientationDegrees = 90,
            facing = LensFacing.BACK,
            zoomRatio = 1f,
        )
        val rect4x = MeteringRegionCalculator.computeMeteringRect(
            normalizedX = 0.5f,
            normalizedY = 0.5f,
            activeArrayWidth = 4000,
            activeArrayHeight = 3000,
            sensorOrientationDegrees = 90,
            facing = LensFacing.BACK,
            zoomRatio = 4f,
        )

        assertTrue(rect4x.width < rect1x.width)
        assertTrue(rect4x.height < rect1x.height)
    }

    @Test
    fun computeMeteringRect_frontCameraMirrorsHorizontalTap() {
        val leftTapFront = MeteringRegionCalculator.computeMeteringRect(
            normalizedX = 0.1f,
            normalizedY = 0.5f,
            activeArrayWidth = 4000,
            activeArrayHeight = 3000,
            sensorOrientationDegrees = 270,
            facing = LensFacing.FRONT,
            zoomRatio = 1f,
        )
        val rightTapFront = MeteringRegionCalculator.computeMeteringRect(
            normalizedX = 0.9f,
            normalizedY = 0.5f,
            activeArrayWidth = 4000,
            activeArrayHeight = 3000,
            sensorOrientationDegrees = 270,
            facing = LensFacing.FRONT,
            zoomRatio = 1f,
        )

        val leftCenterY = (leftTapFront.top + leftTapFront.bottom) / 2
        val rightCenterY = (rightTapFront.top + rightTapFront.bottom) / 2
        // For sensorOrientation=270, viewX maps to sensorNormY; with front mirroring, left tap -> larger sensor Y.
        assertTrue(leftCenterY > rightCenterY)
    }
}
