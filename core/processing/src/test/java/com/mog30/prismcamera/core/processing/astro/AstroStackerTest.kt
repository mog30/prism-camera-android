package com.mog30.prismcamera.core.processing.astro

import com.mog30.prismcamera.core.camera.capture.CapturedYuvFrame
import com.mog30.prismcamera.core.camera.capture.NightBracketRole
import com.mog30.prismcamera.core.processing.night.FrameAlignment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class AstroStackerTest {

    @Test
    fun `star stack sigma-clipping rejects single-frame satellite streak while preserving true star`() = runBlocking {
        val w = 32
        val h = 32
        val cw = w / 2
        val ch = h / 2

        val frames = (0 until 6).map { idx ->
            val yPlane = ByteArray(w * h) { 12.toByte() }
            // Persistent star at (10, 10) present across every sub-exposure.
            yPlane[10 * w + 10] = 220.toByte()
            // Bright satellite streak at (20, 20) present ONLY in frame 2.
            if (idx == 2) {
                yPlane[20 * w + 20] = 250.toByte()
            }
            CapturedYuvFrame(
                width = w,
                height = h,
                yPlane = yPlane,
                uPlane = ByteArray(cw * ch) { 128.toByte() },
                vPlane = ByteArray(cw * ch) { 128.toByte() },
                sensorTimestampNs = (idx + 1) * 4_000_000_000L,
                exposureTimeNs = 4_000_000_000L,
                iso = 1200,
                role = NightBracketRole.ASTRO_LONG,
            )
        }

        val alignments = List(frames.size) { FrameAlignment(0, 0, 0f) }
        val stacked = AstroStacker.stackFrames(frames, alignments, AstroStackMode.STAR_STACK)

        val starLuma = stacked.hdrY[10 * w + 10]
        val satelliteLuma = stacked.hdrY[20 * w + 20]
        val skyLuma = stacked.hdrY[2 * w + 2]

        assertTrue("True star must remain bright (> 0.80), got $starLuma", starLuma > 0.80f)
        assertTrue(
            "Single-frame satellite streak must be clipped down to dark sky (< 0.12), got $satelliteLuma",
            satelliteLuma < 0.12f,
        )
        assertTrue("Dark sky should remain clean (~0.047), got $skyLuma", skyLuma < 0.08f)
    }

    @Test
    fun `light trails mode accumulates moving light sources from every frame into continuous streak`() = runBlocking {
        val w = 32
        val h = 32
        val cw = w / 2
        val ch = h / 2

        val frames = (0 until 5).map { idx ->
            val yPlane = ByteArray(w * h) { 10.toByte() }
            val uPlane = ByteArray(cw * ch) { 128.toByte() }
            val vPlane = ByteArray(cw * ch) { 128.toByte() }

            // Moving bright amber car taillight traveling horizontally across row y=16.
            val lightX = 8 + idx * 2
            yPlane[16 * w + lightX] = 240.toByte()
            vPlane[(16 / 2) * cw + (lightX / 2)] = 210.toByte()

            CapturedYuvFrame(
                width = w,
                height = h,
                yPlane = yPlane,
                uPlane = uPlane,
                vPlane = vPlane,
                sensorTimestampNs = (idx + 1) * 4_000_000_000L,
                exposureTimeNs = 4_000_000_000L,
                iso = 800,
                role = NightBracketRole.ASTRO_LONG,
            )
        }

        val alignments = List(frames.size) { FrameAlignment(0, 0, 0f) }
        val trailed = AstroStacker.stackFrames(frames, alignments, AstroStackMode.LIGHT_TRAILS)

        // Every position along the moving light path must remain bright in the final image.
        for (idx in 0 until 5) {
            val lightX = 8 + idx * 2
            val luma = trailed.hdrY[16 * w + lightX]
            assertTrue("Trail pixel at x=$lightX must be preserved (> 0.85), got $luma", luma > 0.85f)
        }
        // Unlit dark background stays quiet.
        assertTrue("Background should remain dark (< 0.08)", trailed.hdrY[2 * w + 2] < 0.08f)
    }
}
