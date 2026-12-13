package com.mog30.prismcamera.core.camera.capture

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.LiveCameraTelemetry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class NightExposurePlannerAndYuvTest {

    private val fullCaps = ProCapabilities(
        supportsManualSensor = true,
        isoRange = 50..6400,
        exposureTimeRangeNs = 100_000L..30_000_000_000L,
        aeCompensationRange = -12..12,
        aeCompensationStepEv = 1f / 3f,
    )

    @Test
    fun `night plan creates highlight reference and shadow frames strictly within hardware bounds`() {
        val telemetry = LiveCameraTelemetry(
            iso = 1600,
            exposureTimeNs = 60_000_000L, // 1/16s
        )
        val plan = NightExposurePlanner.buildNightPlan(
            capabilities = fullCaps,
            telemetry = telemetry,
            frameCount = 7,
        )

        assertEquals(CaptureSessionMode.NIGHT, plan.mode)
        assertEquals(7, plan.frames.size)
        assertEquals(NightBracketRole.UNDEREXPOSED_HIGHLIGHTS, plan.frames.first().role)
        assertTrue(plan.frames.any { it.role == NightBracketRole.REFERENCE_BASE })
        assertTrue(plan.frames.any { it.role == NightBracketRole.LONG_SHADOWS })

        val under = plan.frames.first()
        val ref = plan.frames.first { it.role == NightBracketRole.REFERENCE_BASE }
        val longFrame = plan.frames.first { it.role == NightBracketRole.LONG_SHADOWS }

        assertTrue(under.exposureTimeNs!! < ref.exposureTimeNs!!)
        assertTrue(longFrame.exposureTimeNs!! >= ref.exposureTimeNs)
        for (f in plan.frames) {
            assertTrue(f.useManualAe)
            assertTrue(f.iso!! in fullCaps.isoRange!!)
            assertTrue(f.exposureTimeNs!! in fullCaps.exposureTimeRangeNs!!)
            assertTrue(
                "Handheld night frame should respect 1/8s ceiling, got ${f.exposureTimeNs}",
                f.exposureTimeNs <= NightExposurePlanner.MAX_HANDHELD_EXPOSURE_NS,
            )
        }
    }

    @Test
    fun `night plan falls back cleanly to AE EV bracketing when manual sensor unsupported`() {
        val limitedCaps = ProCapabilities(
            supportsManualSensor = false,
            aeCompensationRange = -6..6,
            aeCompensationStepEv = 0.5f,
        )
        val plan = NightExposurePlanner.buildNightPlan(capabilities = limitedCaps, frameCount = 5)

        assertEquals(5, plan.frames.size)
        assertFalse(plan.frames.any { it.useManualAe })
        assertEquals(-4, plan.frames.first().evCompensationSteps)
        assertEquals(0, plan.frames[1].evCompensationSteps)
        assertEquals(3, plan.frames.last().evCompensationSteps)
        for (f in plan.frames) {
            assertTrue(f.evCompensationSteps in limitedCaps.aeCompensationRange)
        }
    }

    @Test
    fun `astro plan clamps sub-exposure duration and ISO strictly within hardware limits`() {
        val shortMaxSensorCaps = ProCapabilities(
            supportsManualSensor = true,
            isoRange = 100..3200,
            exposureTimeRangeNs = 100_000L..2_000_000_000L, // max 2s on this sensor
        )
        val plan = NightExposurePlanner.buildAstroPlan(
            capabilities = shortMaxSensorCaps,
            frameCount = 6,
            targetFrameExposureNs = 8_000_000_000L,
            targetIso = 6400,
        )

        assertEquals(CaptureSessionMode.ASTRO, plan.mode)
        assertEquals(6, plan.frames.size)
        for (f in plan.frames) {
            assertEquals(NightBracketRole.ASTRO_LONG, f.role)
            assertEquals(2_000_000_000L, f.exposureTimeNs)
            assertEquals(3200, f.iso)
        }
    }

    @Test
    fun `chooseOptimalYuvBurstSize caps 50MP sensors to memory-safe ~12MP 4x3 size`() {
        val sizes = listOf(
            CameraSize(8160, 6144), // 50MP
            CameraSize(4080, 3060), // 12.5MP 4:3
            CameraSize(3840, 2160), // 8.3MP 16:9
            CameraSize(1920, 1440), // 2.7MP 4:3
        )
        val picked = NightExposurePlanner.chooseOptimalYuvBurstSize(sizes, targetAspectRatio = 4f / 3f)
        assertNotNull(picked)
        assertEquals(CameraSize(4080, 3060), picked)
    }

    @Test
    fun `yuv plane packer unpacks padded and semi-planar interleaved buffers accurately`() {
        // 3x2 chroma plane with pixelStride=2 (NV12/NV21 interleaved) and rowStride=8 (2 bytes padding).
        val raw = byteArrayOf(
            10, 99, 20, 99, 30, 99, 0, 0,
            40, 88, 50, 88, 60, 88, 0, 0,
        )
        val packed = YuvPlanePacker.packPlane(
            buffer = ByteBuffer.wrap(raw),
            planeWidth = 3,
            planeHeight = 2,
            rowStride = 8,
            pixelStride = 2,
        )
        assertArrayEquals(byteArrayOf(10, 20, 30, 40, 50, 60), packed)

        // Tightly packed fast path (pixelStride=1, rowStride=width).
        val tight = byteArrayOf(1, 2, 3, 4, 5, 6)
        val packedTight = YuvPlanePacker.packPlane(
            buffer = ByteBuffer.wrap(tight),
            planeWidth = 3,
            planeHeight = 2,
            rowStride = 3,
            pixelStride = 1,
        )
        assertArrayEquals(tight, packedTight)
    }
}
