package com.mog30.prismcamera.core.gl.lut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Lut3dTest {

    @Test
    fun `identity 3D LUT preserves arbitrary RGB values accurately`() {
        val identity = Lut3dTable.identity(size = 5)
        val out = FloatArray(3)

        identity.sampleTrilinear(0.23f, 0.67f, 0.91f, intensity = 1f, outRgb = out)

        assertEquals(0.23f, out[0], 1e-5f)
        assertEquals(0.67f, out[1], 1e-5f)
        assertEquals(0.91f, out[2], 1e-5f)
    }

    @Test
    fun `cube parser parses 3D LUT with comments title and custom domain and interpolates cleanly`() {
        // 2x2x2 cube that swaps R and B channels (R-fastest, G-middle, B-slowest).
        val cube = """
            # Test channel swap LUT
            TITLE "Swap RB"
            DOMAIN_MIN 0.0 0.0 0.0
            DOMAIN_MAX 1.0 1.0 1.0
            LUT_3D_SIZE 2

            # b=0, g=0: (r=0), (r=1)
            0.0 0.0 0.0
            0.0 0.0 1.0
            # b=0, g=1: (r=0), (r=1)
            0.0 1.0 0.0
            0.0 1.0 1.0
            # b=1, g=0: (r=0), (r=1)
            1.0 0.0 0.0
            1.0 0.0 1.0
            # b=1, g=1: (r=0), (r=1)
            1.0 1.0 0.0
            1.0 1.0 1.0
        """.trimIndent()

        val table = CubeLutParser.parse(cube)
        assertEquals(2, table.size)
        assertEquals("Swap RB", table.title)

        val full = FloatArray(3)
        table.sampleTrilinear(0.8f, 0.3f, 0.2f, intensity = 1f, outRgb = full)
        assertEquals(0.2f, full[0], 1e-5f)
        assertEquals(0.3f, full[1], 1e-5f)
        assertEquals(0.8f, full[2], 1e-5f)

        val half = FloatArray(3)
        table.sampleTrilinear(0.8f, 0.3f, 0.2f, intensity = 0.5f, outRgb = half)
        assertEquals(0.5f, half[0], 1e-5f)
        assertEquals(0.3f, half[1], 1e-5f)
        assertEquals(0.5f, half[2], 1e-5f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `cube parser rejects 1D LUT files`() {
        val cube1d = """
            LUT_1D_SIZE 2
            0.0 0.0 0.0
            1.0 1.0 1.0
        """.trimIndent()
        CubeLutParser.parse(cube1d)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `cube parser rejects truncated RGB data`() {
        val truncated = """
            LUT_3D_SIZE 2
            0.0 0.0 0.0
            1.0 0.0 0.0
        """.trimIndent()
        CubeLutParser.parse(truncated)
    }

    @Test
    fun `toRgb8ByteBuffer encodes exact GL_TEXTURE_3D byte layout`() {
        val table = Lut3dTable.identity(size = 2)
        val buf = table.toRgb8ByteBuffer()
        assertEquals(2 * 2 * 2 * 3, buf.remaining())

        // Entry (r=0, g=0, b=0) -> 0, 0, 0
        assertEquals(0, buf.get(0).toInt() and 0xFF)
        assertEquals(0, buf.get(1).toInt() and 0xFF)
        assertEquals(0, buf.get(2).toInt() and 0xFF)

        // Entry (r=1, g=0, b=0) -> 255, 0, 0
        assertEquals(255, buf.get(3).toInt() and 0xFF)
        assertEquals(0, buf.get(4).toInt() and 0xFF)
        assertEquals(0, buf.get(5).toInt() and 0xFF)

        // Entry (r=1, g=1, b=1) -> 255, 255, 255
        val last = (7 * 3)
        assertEquals(255, buf.get(last).toInt() and 0xFF)
        assertEquals(255, buf.get(last + 1).toInt() and 0xFF)
        assertEquals(255, buf.get(last + 2).toInt() and 0xFF)
    }

    @Test
    fun `built-in LUT library produces valid finite 17x17x17 tables with distinct looks`() {
        assertNull(BuiltInLutLibrary.getTable(LutPresetId.NONE))

        val scratch = FloatArray(3)
        for (preset in BuiltInLutLibrary.presets) {
            if (preset.id == LutPresetId.NONE) continue
            val table = BuiltInLutLibrary.getTable(preset.id)
            assertNotNull("Missing table for ${preset.id}", table)
            assertEquals(BuiltInLutLibrary.DEFAULT_PRESET_SIZE, table!!.size)
            for (v in table.rgbData) {
                assertTrue("Non-finite or out-of-bounds LUT entry: $v", v.isFinite() && v in 0f..1f)
            }
        }

        // Monochrome Leica collapses vivid red-green-blue differences to near-neutral silver tone.
        val mono = BuiltInLutLibrary.getTable(LutPresetId.MONO_LEICA)!!
        mono.sampleTrilinear(0.9f, 0.2f, 0.1f, intensity = 1f, outRgb = scratch)
        assertTrue(
            "Mono preset should collapse chroma (got ${scratch.contentToString()})",
            abs(scratch[0] - scratch[2]) < 0.03f,
        )

        // Cinestill Teal cools dark shadows (B > R on dark neutral gray).
        val cine = BuiltInLutLibrary.getTable(LutPresetId.CINESTILL_TEAL)!!
        cine.sampleTrilinear(0.18f, 0.18f, 0.18f, intensity = 1f, outRgb = scratch)
        assertTrue(
            "Cinestill shadow should lean teal (B > R), got ${scratch.contentToString()}",
            scratch[2] > scratch[0],
        )
    }
}
