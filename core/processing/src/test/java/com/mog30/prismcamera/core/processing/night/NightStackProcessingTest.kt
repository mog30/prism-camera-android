package com.mog30.prismcamera.core.processing.night

import com.mog30.prismcamera.core.camera.capture.CapturedYuvFrame
import com.mog30.prismcamera.core.camera.capture.NightBracketRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class NightStackProcessingTest {

    @Test
    fun `pyramidal frame aligner recovers exact shift even across exposure-bracketed frames`() {
        val w = 128
        val h = 96
        val trueDx = 11
        val trueDy = -7

        val refY = ByteArray(w * h)
        val altY = ByteArray(w * h)

        fun sceneLuma(x: Int, y: Int): Int {
            val base = 90.0 +
                50.0 * sin(x * 0.14) * sin(y * 0.17) +
                35.0 * sin((x + y) * 0.09)
            // Add crisp synthetic building block edges for sharp alignment lock.
            val block = if (x in 44..84 && y in 28..64) 60.0 else 0.0
            return (base + block).toInt().coerceIn(10, 240)
        }

        for (y in 0 until h) {
            for (x in 0 until w) {
                refY[y * w + x] = sceneLuma(x, y).toByte()
                // alt(x + trueDx, y + trueDy) matches ref(x, y), dimmed 0.6x to simulate underexposure.
                val srcX = x - trueDx
                val srcY = y - trueDy
                altY[y * w + x] = (sceneLuma(srcX, srcY) * 0.6f).toInt().coerceIn(0, 255).toByte()
            }
        }

        val neutralU = ByteArray((w / 2) * (h / 2)) { 128.toByte() }
        val neutralV = ByteArray((w / 2) * (h / 2)) { 128.toByte() }

        val ref = CapturedYuvFrame(w, h, refY, neutralU, neutralV, 1_000L, 40_000_000L, 800, NightBracketRole.REFERENCE_BASE)
        val alt = CapturedYuvFrame(w, h, altY, neutralU, neutralV, 2_000L, 24_000_000L, 800, NightBracketRole.UNDEREXPOSED_HIGHLIGHTS)

        val alignment = FrameAligner.alignFrame(ref, alt)
        assertTrue("Expected dx near $trueDx, got ${alignment.dx}", abs(alignment.dx - trueDx) <= 1)
        assertTrue("Expected dy near $trueDy, got ${alignment.dy}", abs(alignment.dy - trueDy) <= 1)
    }

    @Test
    fun `temporal HDR merger reduces noise variance and rejects moving ghost artifacts`() = runBlocking {
        val w = 64
        val h = 64
        val cw = w / 2
        val ch = h / 2
        val trueLuma = 64
        val rng = Random(42)

        val frames = (0 until 6).map { idx ->
            val yPlane = ByteArray(w * h) {
                val noise = rng.nextInt(-22, 23)
                (trueLuma + noise).coerceIn(0, 255).toByte()
            }
            // Inject a bright moving car ghost strictly into frame 3 around center.
            if (idx == 3) {
                for (y in 24..40) {
                    for (x in 24..40) {
                        yPlane[y * w + x] = 245.toByte()
                    }
                }
            }
            CapturedYuvFrame(
                width = w,
                height = h,
                yPlane = yPlane,
                uPlane = ByteArray(cw * ch) { 128.toByte() },
                vPlane = ByteArray(cw * ch) { 128.toByte() },
                sensorTimestampNs = (idx + 1) * 33_000_000L,
                exposureTimeNs = 50_000_000L,
                iso = 1600,
                role = NightBracketRole.REFERENCE_BASE,
            )
        }

        val alignments = List(frames.size) { FrameAlignment(0, 0, 0f) }
        val merged = NightStackMerger.mergeAlignedFrames(
            referenceIndex = 0,
            frames = frames,
            alignments = alignments,
        )

        // Compare noise std-dev in quiet border region vs single reference frame.
        var refVar = 0.0
        var mergedVar = 0.0
        var count = 0
        for (y in 2 until 20) {
            for (x in 2 until 62) {
                val idx = y * w + x
                val rVal = (frames[0].yPlane[idx].toInt() and 0xFF) / 255.0
                val mVal = merged.hdrY[idx].toDouble()
                val truth = trueLuma / 255.0
                refVar += (rVal - truth) * (rVal - truth)
                mergedVar += (mVal - truth) * (mVal - truth)
                count++
            }
        }
        val refStd = sqrt(refVar / count)
        val mergedStd = sqrt(mergedVar / count)
        assertTrue(
            "Expected merged std ($mergedStd) to be much lower than single-frame std ($refStd)",
            mergedStd < refStd * 0.60,
        )

        // Verify ghost artifact at center (32, 32) was strongly suppressed rather than averaged linearly.
        val centerMerged = merged.hdrY[32 * w + 32]
        assertTrue(
            "Ghost pixel should stay close to true scene (${trueLuma / 255f}), got $centerMerged",
            centerMerged < 0.34f,
        )
    }

    @Test
    fun `underexposed highlight frame recovers clipped detail and tone mapper produces valid ARGB`() = runBlocking {
        val w = 32
        val h = 32
        val cw = w / 2
        val ch = h / 2

        val refY = ByteArray(w * h) { 50.toByte() }
        val underY = ByteArray(w * h) { 12.toByte() }
        // Bright neon sign in center: clipped at 255 in reference, cleanly captured at 160 in 0.25x EV frame.
        for (y in 10..22) {
            for (x in 10..22) {
                refY[y * w + x] = 255.toByte()
                underY[y * w + x] = 160.toByte()
            }
        }

        val neutralU = ByteArray(cw * ch) { 128.toByte() }
        val neutralV = ByteArray(cw * ch) { 128.toByte() }

        val ref = CapturedYuvFrame(w, h, refY, neutralU, neutralV, 1L, 40_000_000L, 800, NightBracketRole.REFERENCE_BASE)
        val under = CapturedYuvFrame(w, h, underY, neutralU, neutralV, 2L, 10_000_000L, 800, NightBracketRole.UNDEREXPOSED_HIGHLIGHTS)

        val merged = NightStackMerger.mergeAlignedFrames(
            referenceIndex = 0,
            frames = listOf(ref, under),
            alignments = listOf(FrameAlignment(0, 0, 0f), FrameAlignment(0, 0, 0f)),
        )

        // Recovered highlight radiance should exceed 1.0f (true HDR headroom).
        val signRadiance = merged.hdrY[16 * w + 16]
        assertTrue("Expected recovered HDR radiance > 1.5f, got $signRadiance", signRadiance > 1.5f)

        val argb = HdrToneMapper.toneMapToArgb(merged)
        assertEquals(w * h, argb.size)
        val bgPixel = argb[2 * w + 2]
        val signPixel = argb[16 * w + 16]
        assertEquals(0xFF, (bgPixel ushr 24) and 0xFF)
        assertEquals(0xFF, (signPixel ushr 24) and 0xFF)

        val bgR = (bgPixel ushr 16) and 0xFF
        val signR = (signPixel ushr 16) and 0xFF
        assertTrue("Tone-mapped neon sign ($signR) must remain brighter than night background ($bgR)", signR > bgR + 100)
    }
}
