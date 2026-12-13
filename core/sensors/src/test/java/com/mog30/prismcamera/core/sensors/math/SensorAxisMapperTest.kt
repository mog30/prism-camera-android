package com.mog30.prismcamera.core.sensors.math

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sqrt

class SensorAxisMapperTest {

    @Test
    fun mapDeviceGyroToSensorFrame_preservesMagnitudeAcrossAllOrientationsAndFacings() {
        val wx = 0.42f
        val wy = -1.15f
        val wz = 0.73f
        val expectedNorm = sqrt(wx * wx + wy * wy + wz * wz)

        for (facingFront in listOf(false, true)) {
            for (orientation in listOf(0, 90, 180, 270)) {
                val (mx, my, mz) = SensorAxisMapper.mapDeviceGyroToSensorFrame(
                    wx = wx,
                    wy = wy,
                    wz = wz,
                    sensorOrientationDegrees = orientation,
                    isFrontFacing = facingFront,
                )
                val mappedNorm = sqrt(mx * mx + my * my + mz * mz)
                assertEquals(expectedNorm, mappedNorm, 1e-5f)
            }
        }
    }

    @Test
    fun mapDeviceGyroToSensorFrame_back90RotatesXyPlaneCorrectly() {
        val (mx, my, mz) = SensorAxisMapper.mapDeviceGyroToSensorFrame(
            wx = 1f,
            wy = 2f,
            wz = 3f,
            sensorOrientationDegrees = 90,
            isFrontFacing = false,
        )
        assertEquals(-2f, mx, 1e-6f)
        assertEquals(1f, my, 1e-6f)
        assertEquals(3f, mz, 1e-6f)
    }
}
