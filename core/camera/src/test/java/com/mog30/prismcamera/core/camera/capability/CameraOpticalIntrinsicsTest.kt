package com.mog30.prismcamera.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraOpticalIntrinsicsTest {

    @Test
    fun fromHalCalibration_normalizesFocalLengthAndPrincipalPoint() {
        val intrinsics = OpticalIntrinsicsCalculator.fromHalCalibration(
            calibration = floatArrayOf(3000f, 3000f, 2040f, 1536f, 0f),
            activeWidth = 4080,
            activeHeight = 3072,
            timestampSource = TimestampSource.REALTIME,
        )

        assertNotNull(intrinsics)
        assertTrue(intrinsics!!.isCalibratedByHal)
        assertEquals(TimestampSource.REALTIME, intrinsics.timestampSource)
        assertEquals(3000f / 4080f, intrinsics.fxNorm, 1e-4f)
        assertEquals(3000f / 3072f, intrinsics.fyNorm, 1e-4f)
        assertEquals(0.5f, intrinsics.cxNorm, 1e-4f)
        assertEquals(0.5f, intrinsics.cyNorm, 1e-4f)
    }

    @Test
    fun fromPhysicalSensor_computesNormalizedPinholeFocalLength() {
        val intrinsics = OpticalIntrinsicsCalculator.fromPhysicalSensor(
            focalLengthMm = 6.8f,
            sensorWidthMm = 9.8f,
            sensorHeightMm = 7.35f,
            activeWidth = 4080,
            activeHeight = 3072,
            timestampSource = TimestampSource.UNKNOWN,
        )

        assertFalse(intrinsics.isCalibratedByHal)
        assertEquals(6.8f / 9.8f, intrinsics.fxNorm, 1e-4f)
        assertEquals(6.8f / 7.35f, intrinsics.fyNorm, 1e-4f)
    }

    @Test
    fun computeMaxSafeAngleRad_shrinksWithZoomAndGrowsWithCropMargin() {
        val wide1xSmallCrop = OpticalIntrinsicsCalculator.computeMaxSafeAngleRad(
            fxNorm = 0.72f,
            fyNorm = 0.96f,
            cropMarginFraction = 0.08f,
            zoomRatio = 1f,
        )
        val wide1xLargerCrop = OpticalIntrinsicsCalculator.computeMaxSafeAngleRad(
            fxNorm = 0.72f,
            fyNorm = 0.96f,
            cropMarginFraction = 0.14f,
            zoomRatio = 1f,
        )
        val zoomed3x = OpticalIntrinsicsCalculator.computeMaxSafeAngleRad(
            fxNorm = 0.72f,
            fyNorm = 0.96f,
            cropMarginFraction = 0.14f,
            zoomRatio = 3f,
        )

        assertTrue(wide1xLargerCrop > wide1xSmallCrop)
        assertTrue(zoomed3x < wide1xLargerCrop)
    }
}
