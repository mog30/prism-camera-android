package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.CameraSize
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Deterministic HUD formatters for Pro Photo & Pro Video parameters.
 */
object ProValueFormatter {

    private const val NANOS_PER_SECOND = 1_000_000_000.0

    fun formatShutterSpeed(exposureTimeNs: Long): String {
        if (exposureTimeNs <= 0L) return "AUTO"
        val seconds = exposureTimeNs / NANOS_PER_SECOND
        return if (seconds >= 0.3) {
            if (abs(seconds - seconds.roundToInt()) < 0.05) {
                "${seconds.roundToInt()}s"
            } else {
                String.format(Locale.US, "%.1fs", seconds)
            }
        } else {
            val denominator = (1.0 / seconds).roundToInt().coerceAtLeast(1)
            "1/${denominator}s"
        }
    }

    fun formatIso(iso: Int): String = "ISO $iso"

    fun formatEv(index: Int, stepEv: Float): String {
        val ev = index * stepEv
        return when {
            abs(ev) < 0.05f -> "0.0 EV"
            ev > 0f -> String.format(Locale.US, "+%.1f EV", ev)
            else -> String.format(Locale.US, "%.1f EV", ev)
        }
    }

    fun formatKelvin(kelvin: Int): String = "${kelvin}K"

    fun formatFocusDiopters(diopters: Float): String {
        if (diopters <= 0.05f) return "∞"
        val meters = 1f / diopters
        return if (meters >= 1f) {
            String.format(Locale.US, "%.1fm", meters)
        } else {
            "${(meters * 100f).roundToInt()}cm"
        }
    }

    fun formatResolution(size: CameraSize): String = "${size.width}×${size.height}"

    fun formatMegapixels(size: CameraSize): String {
        val mp = size.area / 1_000_000.0
        return String.format(Locale.US, "%.1f MP", mp)
    }

    fun formatFps(fps: Int): String = "$fps FPS"
}
