package com.mog30.prismcamera.core.camera.capture

import com.mog30.prismcamera.core.camera.capability.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class PanoramaSizeSelectorTest {

    @Test
    fun `chooseKeyframeYuvSize caps high resolution YUV streams to lean 1920x1440 budget`() {
        val sizes = listOf(
            CameraSize(8160, 6144),
            CameraSize(4080, 3060),
            CameraSize(1920, 1440),
            CameraSize(1920, 1080),
            CameraSize(1280, 960),
        )
        val picked = PanoramaSizeSelector.chooseKeyframeYuvSize(sizes, targetAspectRatio = 4f / 3f)
        assertNotNull(picked)
        assertEquals(CameraSize(1920, 1440), picked)
    }
}
