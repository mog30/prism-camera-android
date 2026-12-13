package com.mog30.prismcamera.core.gl.lut

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

enum class LutPresetId {
    NONE,
    PORTRA_WARM,
    CINESTILL_TEAL,
    CLASSIC_CHROME,
    MONO_LEICA,
    VIVID_VELVIA,
}

data class LutPreset(
    val id: LutPresetId,
    val label: String,
    val shortLabel: String,
)

data class LutFilterSpec(
    val presetId: LutPresetId = LutPresetId.NONE,
    val intensity: Float = 1f,
) {
    val clampedIntensity: Float
        get() = intensity.coerceIn(0f, 1f)

    val isActive: Boolean
        get() = presetId != LutPresetId.NONE && clampedIntensity > ACTIVE_EPSILON

    companion object {
        val NONE = LutFilterSpec(presetId = LutPresetId.NONE, intensity = 1f)
        private const val ACTIVE_EPSILON = 0.001f
    }
}

/**
 * Built-in catalog of 17×17×17 film-emulation 3D LUTs generated mathematically once and cached
 * in memory for instant zero-allocation GPU upload and CPU photo post-processing.
 */
object BuiltInLutLibrary {

    const val DEFAULT_PRESET_SIZE = 17

    val presets: List<LutPreset> = listOf(
        LutPreset(LutPresetId.NONE, "Original", "Orig"),
        LutPreset(LutPresetId.PORTRA_WARM, "Portra Warm", "Portra"),
        LutPreset(LutPresetId.CINESTILL_TEAL, "Cine Teal", "Cine"),
        LutPreset(LutPresetId.CLASSIC_CHROME, "Classic Chrome", "Chrome"),
        LutPreset(LutPresetId.MONO_LEICA, "Mono Leica", "Mono"),
        LutPreset(LutPresetId.VIVID_VELVIA, "Vivid Velvia", "Vivid"),
    )

    private val tableCache = ConcurrentHashMap<LutPresetId, Lut3dTable>()

    fun getTable(presetId: LutPresetId): Lut3dTable? {
        if (presetId == LutPresetId.NONE) return null
        return tableCache.computeIfAbsent(presetId) { id ->
            generatePresetTable(id, DEFAULT_PRESET_SIZE)
        }
    }

    private fun generatePresetTable(presetId: LutPresetId, size: Int): Lut3dTable {
        val data = FloatArray(size * size * size * Lut3dTable.CHANNELS)
        val denom = (size - 1).toFloat()
        val out = FloatArray(3)
        var ptr = 0
        for (b in 0 until size) {
            val fb = b / denom
            for (g in 0 until size) {
                val fg = g / denom
                for (r in 0 until size) {
                    val fr = r / denom
                    gradeColor(presetId, fr, fg, fb, out)
                    data[ptr++] = out[0].coerceIn(0f, 1f)
                    data[ptr++] = out[1].coerceIn(0f, 1f)
                    data[ptr++] = out[2].coerceIn(0f, 1f)
                }
            }
        }
        val title = presets.firstOrNull { it.id == presetId }?.label ?: presetId.name
        return Lut3dTable(size = size, rgbData = data, title = title)
    }

    private fun gradeColor(
        presetId: LutPresetId,
        rIn: Float,
        gIn: Float,
        bIn: Float,
        out: FloatArray,
    ) {
        when (presetId) {
            LutPresetId.NONE -> {
                out[0] = rIn
                out[1] = gIn
                out[2] = bIn
            }

            LutPresetId.PORTRA_WARM -> {
                // Soft film S-curve, lifted warm shadows, golden skin highlights, gentle greens.
                var r = filmSCurve(rIn, contrast = 0.14f, lift = 0.030f, rolloff = 0.97f)
                var g = filmSCurve(gIn, contrast = 0.12f, lift = 0.024f, rolloff = 0.96f)
                var b = filmSCurve(bIn, contrast = 0.10f, lift = 0.018f, rolloff = 0.93f)

                val luma = luma(r, g, b)
                // Warm midtones & highlights, subtle cool-neutral deep shadows.
                r += 0.032f * luma
                g += 0.012f * luma
                b -= 0.028f * luma

                val sat = applySaturation(r, g, b, factor = 0.94f)
                out[0] = sat[0]
                out[1] = sat[1]
                out[2] = sat[2]
            }

            LutPresetId.CINESTILL_TEAL -> {
                // Cinema teal shadows + warm amber highlights with punchy contrast.
                var r = filmSCurve(rIn, contrast = 0.28f, lift = 0.012f, rolloff = 0.98f)
                var g = filmSCurve(gIn, contrast = 0.24f, lift = 0.018f, rolloff = 0.97f)
                var b = filmSCurve(bIn, contrast = 0.22f, lift = 0.026f, rolloff = 0.95f)

                val luma = luma(r, g, b)
                val shadowWeight = (1f - luma).pow(1.6f)
                val highlightWeight = luma.pow(1.4f)

                // Push shadows toward cyan-teal, highlights toward tungsten amber.
                r = r - 0.055f * shadowWeight + 0.060f * highlightWeight
                g = g + 0.028f * shadowWeight + 0.015f * highlightWeight
                b = b + 0.072f * shadowWeight - 0.055f * highlightWeight

                val sat = applySaturation(r, g, b, factor = 1.08f)
                out[0] = sat[0]
                out[1] = sat[1]
                out[2] = sat[2]
            }

            LutPresetId.CLASSIC_CHROME -> {
                // Documentary muted tones, deep shadow roll-in, subtle cool skies and warm earth.
                var r = filmSCurve(rIn, contrast = 0.30f, lift = 0.008f, rolloff = 0.95f)
                var g = filmSCurve(gIn, contrast = 0.28f, lift = 0.010f, rolloff = 0.95f)
                var b = filmSCurve(bIn, contrast = 0.26f, lift = 0.014f, rolloff = 0.96f)

                // Slight green-toward-cyan shift typical of Classic Chrome.
                val gNew = g * 0.96f + b * 0.04f
                val bNew = b * 0.93f + g * 0.07f
                r *= 1.02f
                g = gNew
                b = bNew

                val sat = applySaturation(r, g, b, factor = 0.78f)
                out[0] = sat[0]
                out[1] = sat[1]
                out[2] = sat[2]
            }

            LutPresetId.MONO_LEICA -> {
                // High-microcontrast red-weighted monochrome (brightens skin, deepens skies).
                val monoRaw = (0.36f * rIn + 0.54f * gIn + 0.10f * bIn).coerceIn(0f, 1f)
                val curved = filmSCurve(monoRaw, contrast = 0.42f, lift = 0.012f, rolloff = 0.985f)
                // Ultra-subtle warm silver-gelatin paper tint.
                out[0] = curved * 1.006f
                out[1] = curved
                out[2] = curved * 0.988f
            }

            LutPresetId.VIVID_VELVIA -> {
                // Slide-film rich contrast and vibrant chroma.
                val r = filmSCurve(rIn, contrast = 0.34f, lift = 0.004f, rolloff = 0.99f)
                val g = filmSCurve(gIn, contrast = 0.34f, lift = 0.004f, rolloff = 0.99f)
                val b = filmSCurve(bIn, contrast = 0.36f, lift = 0.006f, rolloff = 0.99f)

                val sat = applySaturation(r, g, b, factor = 1.28f)
                out[0] = sat[0]
                out[1] = sat[1]
                out[2] = sat[2]
            }
        }
    }

    private fun filmSCurve(
        x: Float,
        contrast: Float,
        lift: Float,
        rolloff: Float,
    ): Float {
        val clamped = x.coerceIn(0f, 1f)
        val sCurve = clamped - (contrast * 0.25f) * sin(2.0 * PI * clamped).toFloat()
        return (lift + sCurve * (rolloff - lift)).coerceIn(0f, 1f)
    }

    private fun luma(r: Float, g: Float, b: Float): Float =
        (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)

    private fun applySaturation(r: Float, g: Float, b: Float, factor: Float): FloatArray {
        val y = luma(r, g, b)
        return floatArrayOf(
            (y + (r - y) * factor).coerceIn(0f, 1f),
            (y + (g - y) * factor).coerceIn(0f, 1f),
            (y + (b - y) * factor).coerceIn(0f, 1f),
        )
    }
}
