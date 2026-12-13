package com.mog30.prismcamera.core.sensors.math

/**
 * Maps Android device-frame gyroscope readings `(wx, wy, wz)` (in rad/s, natural portrait frame:
 * +X right, +Y up, +Z out of screen) into the camera sensor's native right-handed coordinate frame
 * accounting for `CameraCharacteristics.SENSOR_ORIENTATION` and lens facing.
 */
object SensorAxisMapper {

    fun mapDeviceGyroToSensorFrame(
        wx: Float,
        wy: Float,
        wz: Float,
        sensorOrientationDegrees: Int,
        isFrontFacing: Boolean,
    ): Triple<Float, Float, Float> {
        val normalized = ((sensorOrientationDegrees % 360) + 360) % 360
        return if (!isFrontFacing) {
            when (normalized) {
                90 -> Triple(-wy, wx, wz)
                180 -> Triple(-wx, -wy, wz)
                270 -> Triple(wy, -wx, wz)
                else -> Triple(wx, wy, wz)
            }
        } else {
            // Front camera looks along +Z_dev (opposite optical axis), preserving right-handedness.
            when (normalized) {
                90 -> Triple(-wy, -wx, -wz)
                180 -> Triple(wx, -wy, -wz)
                270 -> Triple(wy, wx, -wz)
                else -> Triple(-wx, wy, -wz)
            }
        }
    }
}
