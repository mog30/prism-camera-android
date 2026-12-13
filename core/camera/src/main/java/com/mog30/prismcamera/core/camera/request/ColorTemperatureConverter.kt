package com.mog30.prismcamera.core.camera.request

import android.hardware.camera2.params.RggbChannelVector
import kotlin.math.ln
import kotlin.math.pow

/**
 * Pure Kotlin representation of Camera2 `COLOR_CORRECTION_GAINS` (RGGB Bayer channel multipliers).
 */
data class WbChannelGains(
    val red: Float,
    val greenEven: Float,
    val greenOdd: Float,
    val blue: Float,
) {
    fun toRggbChannelVector(): RggbChannelVector =
        RggbChannelVector(red, greenEven, greenOdd, blue)

    companion object {
        fun fromRggbChannelVector(vector: RggbChannelVector): WbChannelGains = WbChannelGains(
            red = vector.red,
            greenEven = vector.greenEven,
            greenOdd = vector.greenOdd,
            blue = vector.blue,
        )
    }
}

/**
 * Converts manual white balance color temperature in Kelvin ([MIN_KELVIN]..[MAX_KELVIN]) into
 * Camera2 `COLOR_CORRECTION_GAINS` normalized so all channel multipliers are >= 1.0f.
 *
 * Follows standard photographic white balance semantics:
 * - Lower Kelvin (e.g. 2800K tungsten) neutralizes warm light -> higher blue gain, lower red gain.
 * - Neutral daylight (5600K) -> unity gains (1.0, 1.0, 1.0, 1.0).
 * - Higher Kelvin (e.g. 8000K shade) neutralizes cool light -> higher red gain, lower blue gain.
 */
object ColorTemperatureConverter {

    const val MIN_KELVIN = 2_000
    const val MAX_KELVIN = 10_000
    const val NEUTRAL_DAYLIGHT_KELVIN = 5_600

    private const val MIN_CHANNEL_CLAMP = 50.0
    private const val SENSOR_GAMMA = 1.35

    private val neutralReference: Pair<Double, Double> by lazy {
        rawRatiosForKelvin(NEUTRAL_DAYLIGHT_KELVIN)
    }

    fun kelvinToGains(kelvin: Int): WbChannelGains {
        val clampedKelvin = kelvin.coerceIn(MIN_KELVIN, MAX_KELVIN)
        val (rawRed, rawBlue) = rawRatiosForKelvin(clampedKelvin)
        val (refRed, refBlue) = neutralReference

        val normRed = rawRed / refRed
        val normGreen = 1.0
        val normBlue = rawBlue / refBlue

        val minChannel = minOf(normRed, normGreen, normBlue).coerceAtLeast(1e-6)
        val red = (normRed / minChannel).toFloat()
        val green = (normGreen / minChannel).toFloat()
        val blue = (normBlue / minChannel).toFloat()

        return WbChannelGains(
            red = red,
            greenEven = green,
            greenOdd = green,
            blue = blue,
        )
    }

    /**
     * Estimates the closest color temperature in Kelvin corresponding to [gains] via monotonic
     * binary search on the red-to-blue gain ratio.
     */
    fun estimateKelvinFromGains(gains: WbChannelGains): Int {
        if (gains.red <= 0f || gains.blue <= 0f) return NEUTRAL_DAYLIGHT_KELVIN
        val targetRedOverBlue = gains.red.toDouble() / gains.blue.toDouble()

        var low = MIN_KELVIN
        var high = MAX_KELVIN
        while (high - low > 1) {
            val mid = (low + high) ushr 1
            val midGains = kelvinToGains(mid)
            val midRatio = midGains.red.toDouble() / midGains.blue.toDouble()
            if (midRatio < targetRedOverBlue) {
                low = mid
            } else {
                high = mid
            }
        }
        return low
    }

    private fun rawRatiosForKelvin(kelvin: Int): Pair<Double, Double> {
        val temp = kelvin / 100.0
        val r = if (temp <= 66.0) {
            255.0
        } else {
            329.698727446 * (temp - 60.0).pow(-0.1332047592)
        }.coerceIn(MIN_CHANNEL_CLAMP, 255.0)

        val g = if (temp <= 66.0) {
            99.4708025861 * ln(temp) - 161.1195681661
        } else {
            288.1221695283 * (temp - 60.0).pow(-0.0755148492)
        }.coerceIn(MIN_CHANNEL_CLAMP, 255.0)

        val b = when {
            temp >= 66.0 -> 255.0
            temp <= 19.0 -> MIN_CHANNEL_CLAMP
            else -> 138.5177312231 * ln(temp - 10.0) - 305.0447927307
        }.coerceIn(MIN_CHANNEL_CLAMP, 255.0)

        val rawRedGain = (g / r).pow(SENSOR_GAMMA)
        val rawBlueGain = (g / b).pow(SENSOR_GAMMA)
        return rawRedGain to rawBlueGain
    }
}
