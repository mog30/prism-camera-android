package com.mog30.prismcamera.core.camera.request

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorTemperatureConverterTest {

    @Test
    fun kelvinToGains_neutralDaylightIsUnity() {
        val gains = ColorTemperatureConverter.kelvinToGains(
            ColorTemperatureConverter.NEUTRAL_DAYLIGHT_KELVIN,
        )
        assertEquals(1f, gains.red, 0.001f)
        assertEquals(1f, gains.greenEven, 0.001f)
        assertEquals(1f, gains.greenOdd, 0.001f)
        assertEquals(1f, gains.blue, 0.001f)
    }

    @Test
    fun kelvinToGains_tungstenBoostsBlueAndShadeBoostsRed() {
        val tungsten = ColorTemperatureConverter.kelvinToGains(2_800)
        val shade = ColorTemperatureConverter.kelvinToGains(8_000)

        assertTrue("2800K must boost blue relative to red", tungsten.blue > tungsten.red)
        assertTrue("8000K must boost red relative to blue", shade.red > shade.blue)
    }

    @Test
    fun kelvinToGains_allChannelsNormalizedAtLeastOneAndMonotonic() {
        var previousRatio = 0.0
        for (kelvin in 2_000..10_000 step 400) {
            val g = ColorTemperatureConverter.kelvinToGains(kelvin)
            assertTrue(g.red >= 1f)
            assertTrue(g.greenEven >= 1f)
            assertTrue(g.greenOdd >= 1f)
            assertTrue(g.blue >= 1f)

            val ratio = g.red.toDouble() / g.blue.toDouble()
            assertTrue(
                "Expected red/blue ratio to increase monotonically at ${kelvin}K",
                ratio >= previousRatio,
            )
            previousRatio = ratio
        }
    }

    @Test
    fun estimateKelvinFromGains_roundTripsAccurately() {
        val sampleKelvins = listOf(2_500, 3_200, 4_500, 5_600, 6_800, 8_500, 9_800)
        for (expected in sampleKelvins) {
            val gains = ColorTemperatureConverter.kelvinToGains(expected)
            val estimated = ColorTemperatureConverter.estimateKelvinFromGains(gains)
            assertEquals(expected.toDouble(), estimated.toDouble(), 10.0)
        }
    }
}
