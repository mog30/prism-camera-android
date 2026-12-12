package com.mog30.prismcamera.core.camera.capture

import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.LensFacing

object OrientationCalculator {

    /**
     * Rounds an arbitrary clockwise device orientation angle (0..359 from OrientationEventListener)
     * to the nearest cardinal angle (0, 90, 180, 270).
     */
    fun roundToCardinalDegrees(rawDegrees: Int): Int {
        if (rawDegrees < 0) return 0
        val normalized = ((rawDegrees % 360) + 360) % 360
        return (((normalized + 45) / 90) * 90) % 360
    }

    /**
     * Converts [android.view.Display.getRotation] ([Surface.ROTATION_0]..[Surface.ROTATION_270])
     * into clockwise device orientation degrees matching [android.view.OrientationEventListener].
     */
    fun surfaceRotationToDeviceClockwiseDegrees(surfaceRotation: Int): Int = when (surfaceRotation) {
        Surface.ROTATION_0 -> 0
        Surface.ROTATION_90 -> 270
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 90
        else -> 0
    }

    /**
     * Computes the EXIF [android.hardware.camera2.CaptureRequest.JPEG_ORIENTATION] in degrees so
     * that captured JPEGs display upright regardless of sensor mounting angle and device rotation.
     */
    fun computeJpegOrientation(
        sensorOrientationDegrees: Int,
        deviceClockwiseDegrees: Int,
        facing: LensFacing,
    ): Int {
        val cardinalDevice = roundToCardinalDegrees(deviceClockwiseDegrees)
        val normalizedSensor = ((sensorOrientationDegrees % 360) + 360) % 360
        return when (facing) {
            LensFacing.FRONT -> (normalizedSensor - cardinalDevice + 360) % 360
            LensFacing.BACK, LensFacing.EXTERNAL -> (normalizedSensor + cardinalDevice) % 360
        }
    }
}
