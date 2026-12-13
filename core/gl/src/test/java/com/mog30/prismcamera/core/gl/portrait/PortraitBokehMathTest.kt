package com.mog30.prismcamera.core.gl.portrait

import com.mog30.prismcamera.core.camera.request.PortraitFocusMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PortraitBokehMathTest {

    @Test
    fun `circle of confusion is strictly zero inside subject core and ramps smoothly outside`() {
        val mask = PortraitFocusMask(
            centerX = 0.5f,
            centerY = 0.45f,
            radiusX = 0.20f,
            radiusY = 0.25f,
            hasDetectedFace = true,
        )

        // Exact center and inner core stay 100% crisp.
        assertEquals(0f, PortraitBokehMath.computeCircleOfConfusion(0.5f, 0.45f, mask, 0.85f), 1e-6f)
        assertEquals(0f, PortraitBokehMath.computeCircleOfConfusion(0.58f, 0.48f, mask, 0.85f), 1e-6f)

        // Transition ring increases monotonically toward full strength at far corners.
        val midRing = PortraitBokehMath.computeCircleOfConfusion(0.75f, 0.45f, mask, 0.85f)
        val farCorner = PortraitBokehMath.computeCircleOfConfusion(0.02f, 0.02f, mask, 0.85f)

        assertTrue("Expected positive CoC in transition ring, got $midRing", midRing > 0.05f && midRing < 0.85f)
        assertEquals(0.85f, farCorner, 1e-4f)

        // Zero bokeh strength disables blur everywhere.
        assertEquals(0f, PortraitBokehMath.computeCircleOfConfusion(0.02f, 0.02f, mask, 0f), 1e-6f)
    }

    @Test
    fun `shoulder boost keeps lower torso sharper than equivalent offset above head`() {
        val mask = PortraitFocusMask(centerX = 0.5f, centerY = 0.45f, radiusX = 0.20f, radiusY = 0.20f)
        val aboveHead = PortraitBokehMath.computeCircleOfConfusion(0.72f, 0.28f, mask, 1f)
        val belowShoulder = PortraitBokehMath.computeCircleOfConfusion(0.72f, 0.62f, mask, 1f)

        assertTrue(
            "Expected shoulder area to be less blurred ($belowShoulder) than above head ($aboveHead)",
            belowShoulder < aboveHead,
        )
    }

    @Test
    fun `exif orientation mapping rotates focus mask accurately and round-trips after 4x90`() {
        val upright = PortraitFocusMask(
            centerX = 0.30f,
            centerY = 0.20f,
            radiusX = 0.18f,
            radiusY = 0.30f,
            hasDetectedFace = true,
        )

        val rot90 = PortraitBokehMath.mapUprightMaskToRawBuffer(upright, exifClockwiseDegrees = 90)
        assertEquals(0.20f, rot90.centerX, 1e-5f)
        assertEquals(0.70f, rot90.centerY, 1e-5f)
        assertEquals(0.30f, rot90.radiusX, 1e-5f)
        assertEquals(0.18f, rot90.radiusY, 1e-5f)

        var current = upright
        repeat(4) {
            current = PortraitBokehMath.mapUprightMaskToRawBuffer(current, exifClockwiseDegrees = 90)
        }
        assertEquals(upright.centerX, current.centerX, 1e-5f)
        assertEquals(upright.centerY, current.centerY, 1e-5f)
        assertEquals(upright.radiusX, current.radiusX, 1e-5f)
        assertEquals(upright.radiusY, current.radiusY, 1e-5f)
    }
}
