package com.mog30.prismcamera.core.camera.capture

import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.LensFacing
import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationCalculatorTest {

    @Test
    fun roundToCardinalDegrees_snapsToNearest90Degrees() {
        assertEquals(0, OrientationCalculator.roundToCardinalDegrees(0))
        assertEquals(0, OrientationCalculator.roundToCardinalDegrees(44))
        assertEquals(90, OrientationCalculator.roundToCardinalDegrees(45))
        assertEquals(90, OrientationCalculator.roundToCardinalDegrees(134))
        assertEquals(180, OrientationCalculator.roundToCardinalDegrees(135))
        assertEquals(270, OrientationCalculator.roundToCardinalDegrees(260))
        assertEquals(0, OrientationCalculator.roundToCardinalDegrees(350))
    }

    @Test
    fun surfaceRotationToDeviceClockwiseDegrees_mapsAllSurfaceRotations() {
        assertEquals(0, OrientationCalculator.surfaceRotationToDeviceClockwiseDegrees(Surface.ROTATION_0))
        assertEquals(270, OrientationCalculator.surfaceRotationToDeviceClockwiseDegrees(Surface.ROTATION_90))
        assertEquals(180, OrientationCalculator.surfaceRotationToDeviceClockwiseDegrees(Surface.ROTATION_180))
        assertEquals(90, OrientationCalculator.surfaceRotationToDeviceClockwiseDegrees(Surface.ROTATION_270))
    }

    @Test
    fun computeJpegOrientation_backCameraStandard90Sensor() {
        assertEquals(90, OrientationCalculator.computeJpegOrientation(90, 0, LensFacing.BACK))
        assertEquals(180, OrientationCalculator.computeJpegOrientation(90, 90, LensFacing.BACK))
        assertEquals(270, OrientationCalculator.computeJpegOrientation(90, 180, LensFacing.BACK))
        assertEquals(0, OrientationCalculator.computeJpegOrientation(90, 270, LensFacing.BACK))
    }

    @Test
    fun computeJpegOrientation_frontCameraStandard270Sensor() {
        assertEquals(270, OrientationCalculator.computeJpegOrientation(270, 0, LensFacing.FRONT))
        assertEquals(180, OrientationCalculator.computeJpegOrientation(270, 90, LensFacing.FRONT))
        assertEquals(90, OrientationCalculator.computeJpegOrientation(270, 180, LensFacing.FRONT))
        assertEquals(0, OrientationCalculator.computeJpegOrientation(270, 270, LensFacing.FRONT))
    }
}
