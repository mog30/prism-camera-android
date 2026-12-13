package com.mog30.prismcamera.core.sensors.stabilization

import com.mog30.prismcamera.core.sensors.gyro.GyroRingBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class GyroRingBufferAndFilterTest {

    @Test
    fun gyroRingBuffer_integratesConstantRateAndInterpolatesMidSample() {
        val buffer = GyroRingBuffer(capacity = 512)
        val omegaZ = (PI / 2.0).toFloat() // 90 deg/sec
        val stepNs = 2_500_000L // 400 Hz
        val startNs = 1_000_000_000L

        for (i in 0..400) {
            buffer.pushGyroSample(startNs + i * stepNs, 0f, 0f, omegaZ)
        }

        val halfSec = buffer.sampleOrientationAt(startNs + 500_000_000L)
        val fullSec = buffer.sampleOrientationAt(startNs + 1_000_000_000L)
        assertNotNull(halfSec)
        assertNotNull(fullSec)

        assertEquals((PI / 4.0).toFloat(), halfSec!!.rotationAngleRad(), 0.005f)
        assertEquals((PI / 2.0).toFloat(), fullSec!!.rotationAngleRad(), 0.005f)

        val delta = buffer.sampleDeltaRotation(startNs + 250_000_000L, startNs + 750_000_000L)
        assertEquals((PI / 4.0).toFloat(), delta.rotationAngleRad(), 0.005f)
    }

    @Test
    fun stabilizationMotionFilter_clampsFastPanWithinCropBudgetAndCapturesRollingShutterSkew() {
        val buffer = GyroRingBuffer(capacity = 1024)
        val maxAngle = 0.12f
        val filter = StabilizationMotionFilter(
            gyroRingBuffer = buffer,
            config = StabilizationConfig(
                smoothingTimeConstantSec = 0.25f,
                defaultMaxCorrectionAngleRad = maxAngle,
                rollingShutterSlices = 12,
            ),
        )

        val startNs = 10_000_000_000L
        val stepNs = 2_500_000L // 400 Hz
        // Simulate fast 1.8 rad/s (~103 deg/s) yaw pan over 0.6 seconds.
        for (i in 0..240) {
            buffer.pushGyroSample(startNs + i * stepNs, 0f, 1.8f, 0f)
        }

        val frameIntervalNs = 33_333_333L // 30 fps
        val exposureNs = 8_000_000L
        val rollingShutterSkewNs = 16_000_000L // 16ms sensor readout

        var lastResult: FrameStabilizationResult? = null
        for (f in 0 until 15) {
            val frameTs = startNs + f * frameIntervalNs
            val result = filter.computeFrameStabilization(
                frameStartTimestampNs = frameTs,
                exposureTimeNs = exposureNs,
                rollingShutterSkewNs = rollingShutterSkewNs,
                maxCorrectionAngleRad = maxAngle,
            )
            assertNotNull(result)
            lastResult = result!!

            assertEquals(13, result.rowCorrections.size)
            assertTrue(
                "Center correction exceeded crop budget: ${result.centerCorrection.rotationAngleRad()}",
                result.centerCorrection.rotationAngleRad() <= maxAngle + 1e-4f,
            )
            for (rowQ in result.rowCorrections) {
                assertTrue(
                    "Row correction exceeded crop budget: ${rowQ.rotationAngleRad()}",
                    rowQ.rotationAngleRad() <= maxAngle + 1e-4f,
                )
            }
        }

        // Verify top and bottom rolling-shutter slices differ under rapid motion.
        val firstRow = lastResult!!.rowCorrections.first()
        val lastRow = lastResult.rowCorrections.last()
        assertTrue(
            "Expected rolling-shutter top and bottom slices to diverge during fast pan",
            firstRow.angleTo(lastRow) > 0.005f,
        )
    }

    @Test
    fun stabilizationMotionFilter_attenuatesHighFrequencyHandJitter() {
        val buffer = GyroRingBuffer(capacity = 1024)
        val filter = StabilizationMotionFilter(
            gyroRingBuffer = buffer,
            config = StabilizationConfig(
                smoothingTimeConstantSec = 0.30f,
                defaultMaxCorrectionAngleRad = 0.20f,
                rollingShutterSlices = 4,
            ),
        )

        val startNs = 5_000_000_000L
        val stepNs = 2_500_000L
        // 6 Hz sinusoidal hand shake (amplitude ~0.06 rad).
        for (i in 0..400) {
            val tSec = i * 0.0025
            val wy = (0.06 * 2.0 * PI * 6.0 * sin(2.0 * PI * 6.0 * tSec)).toFloat()
            buffer.pushGyroSample(startNs + i * stepNs, 0f, wy, 0f)
        }

        var maxCorrection = 0f
        for (f in 0 until 25) {
            val res = filter.computeFrameStabilization(
                frameStartTimestampNs = startNs + f * 33_333_333L,
                exposureTimeNs = 4_000_000L,
                rollingShutterSkewNs = 10_000_000L,
            )!!
            maxCorrection = maxOf(maxCorrection, res.centerCorrection.rotationAngleRad())
        }

        assertTrue("Expected active counter-rotation against 6Hz jitter", maxCorrection > 0.02f)
    }
}
