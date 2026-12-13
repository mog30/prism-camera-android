package com.mog30.prismcamera.core.processing.panorama

import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capture.CapturedPanoramaSequence
import com.mog30.prismcamera.core.camera.capture.CapturedYuvFrame
import com.mog30.prismcamera.core.camera.capture.NightBracketRole
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureMode
import com.mog30.prismcamera.core.camera.capture.PanoramaKeyFrame
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

class PanoramaStitcherTest {

    @Test
    fun `wrapAngleDiffDegrees returns shortest signed arc across 360 boundary`() {
        assertEquals(-10f, GeometricPanoramaStitcher.wrapAngleDiffDegrees(355f, 5f), 1e-4f)
        assertEquals(10f, GeometricPanoramaStitcher.wrapAngleDiffDegrees(5f, 355f), 1e-4f)
        assertEquals(0f, GeometricPanoramaStitcher.wrapAngleDiffDegrees(360f, 0f), 1e-4f)
    }

    @Test
    fun `geometric stitcher produces wide cylindrical panorama with smooth seam blending`() = runBlocking {
        val w = 96
        val h = 72
        val hFov = 60f
        val vFov = 45f

        val frames = listOf(0f, 20f, 40f, 60f, 80f).mapIndexed { idx, yaw ->
            val yPlane = ByteArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val worldYaw = yaw + ((x / w.toFloat()) - 0.5f) * hFov
                    val luma = (110f + 90f * ((worldYaw + 30f) / 140f)).toInt().coerceIn(20, 235)
                    yPlane[y * w + x] = luma.toByte()
                }
            }
            PanoramaKeyFrame(
                index = idx,
                yuvFrame = CapturedYuvFrame(
                    width = w,
                    height = h,
                    yPlane = yPlane,
                    uPlane = ByteArray((w / 2) * (h / 2)) { 128.toByte() },
                    vPlane = ByteArray((w / 2) * (h / 2)) { 128.toByte() },
                    sensorTimestampNs = (idx + 1) * 100_000_000L,
                    exposureTimeNs = 20_000_000L,
                    iso = 200,
                    role = NightBracketRole.REFERENCE_BASE,
                ),
                yawDegrees = yaw,
                pitchDegrees = 0f,
                rollDegrees = 0f,
            )
        }

        val sequence = CapturedPanoramaSequence(
            mode = PanoramaCaptureMode.STANDARD,
            frames = frames,
            horizontalFovDegrees = hFov,
            verticalFovDegrees = vFov,
            jpegOrientationDegrees = 0,
            sensorOrientationDegrees = 0,
            facing = LensFacing.BACK,
        )

        val stitcher = GeometricPanoramaStitcher()
        val result = stitcher.stitch(sequence).getOrThrow()

        assertEquals(PanoramaProjection.CYLINDRICAL, result.projection)
        assertEquals(StitchBackendKind.GEOMETRIC_CPU, result.backendUsed)
        assertTrue(
            "Expected wide panorama (w=${result.width} > h=${result.height} * 2)",
            result.width > result.height * 2,
        )

        // Mid-row brightness should increase smoothly from left to right with zero black gaps.
        val midRow = (result.height / 2) * result.width
        val leftR = (result.argbPixels[midRow + result.width / 8] ushr 16) and 0xFF
        val midR = (result.argbPixels[midRow + result.width / 2] ushr 16) and 0xFF
        val rightR = (result.argbPixels[midRow + (result.width * 7) / 8] ushr 16) and 0xFF
        assertTrue("Expected smooth left->mid->right gradient ($leftR < $midR < $rightR)", leftR < midR && midR < rightR)
    }

    @Test
    fun `360 spherical stitcher blends seamlessly across 360 to 0 wrap boundary`() = runBlocking {
        val w = 80
        val h = 60
        val hFov = 60f
        val vFov = 45f

        val frames = (0 until 12).map { idx ->
            val yaw = idx * 30f
            val yPlane = ByteArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val worldYawDeg = yaw + ((x / w.toFloat()) - 0.5f) * hFov
                    // Periodic 360° sky luminance: cos(yaw) matches seamlessly at 0° and 360°.
                    val luma = (130.0 + 70.0 * cos(worldYawDeg * PI / 180.0)).toInt().coerceIn(20, 235)
                    yPlane[y * w + x] = luma.toByte()
                }
            }
            PanoramaKeyFrame(
                index = idx,
                yuvFrame = CapturedYuvFrame(
                    width = w,
                    height = h,
                    yPlane = yPlane,
                    uPlane = ByteArray((w / 2) * (h / 2)) { 128.toByte() },
                    vPlane = ByteArray((w / 2) * (h / 2)) { 128.toByte() },
                    sensorTimestampNs = (idx + 1) * 100_000_000L,
                    exposureTimeNs = 20_000_000L,
                    iso = 200,
                    role = NightBracketRole.REFERENCE_BASE,
                ),
                yawDegrees = yaw,
                pitchDegrees = 0f,
                rollDegrees = 0f,
            )
        }

        val sequence = CapturedPanoramaSequence(
            mode = PanoramaCaptureMode.SPHERICAL_360,
            frames = frames,
            horizontalFovDegrees = hFov,
            verticalFovDegrees = vFov,
            jpegOrientationDegrees = 0,
            sensorOrientationDegrees = 0,
            facing = LensFacing.BACK,
        )

        val result = GeometricPanoramaStitcher().stitch(sequence).getOrThrow()
        assertEquals(PanoramaProjection.EQUIRECTANGULAR_360, result.projection)
        assertEquals(360f, result.horizontalCoverageDegrees, 1e-4f)

        val midRow = (result.height / 2) * result.width
        val leftEdgeR = (result.argbPixels[midRow + 1] ushr 16) and 0xFF
        val rightEdgeR = (result.argbPixels[midRow + result.width - 2] ushr 16) and 0xFF
        assertTrue(
            "360° wrap edges should match seamlessly (left=$leftEdgeR, right=$rightEdgeR)",
            abs(leftEdgeR - rightEdgeR) <= 8,
        )
    }

    @Test
    fun `delegating stitcher falls back from unbundled AI stub to geometric stitcher`() = runBlocking {
        val stub = LocalAiPanoramaStitcherStub()
        val geometric = GeometricPanoramaStitcher()
        val delegating = DelegatingPanoramaStitcher(
            localAiStitcher = stub,
            geometricFallback = geometric,
        )

        assertEquals(StitchBackendKind.GEOMETRIC_CPU, delegating.backendKind)
        assertTrue(delegating.isAvailable)
    }
}
