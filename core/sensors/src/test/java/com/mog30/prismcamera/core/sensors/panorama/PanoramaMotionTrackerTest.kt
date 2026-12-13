package com.mog30.prismcamera.core.sensors.panorama

import com.mog30.prismcamera.core.sensors.gyro.GyroRingBuffer
import com.mog30.prismcamera.core.sensors.math.Quaternion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class PanoramaMotionTrackerTest {

    @Test
    fun `fov and overlap step angle calculations stay accurate and bounded`() {
        // Normalized focal ~0.72 -> ~69.5 deg wide lens.
        val fov = PanoramaMotionTracker.computeFovDegrees(0.72f)
        assertTrue("Expected wide FOV ~69 deg, got $fov", fov in 67f..72f)

        val step = PanoramaMotionTracker.computeStepAngleDegrees(fov, overlapFraction = 0.70f)
        assertEquals(fov * 0.30f, step, 0.2f)
    }

    @Test
    fun `full 360 degree sweep unwraps cleanly across 180 boundary and triggers periodic keyframes`() {
        val tracker = PanoramaMotionTracker(GyroRingBuffer())
        val startSnap = tracker.start(
            maxSweepDegrees = 360f,
            horizontalFovDegrees = 60f, // 70% overlap -> 18 deg step
            overlapFraction = 0.70f,
            startTimestampNs = 0L,
            initialOrientation = Quaternion.IDENTITY,
        )
        assertTrue(startSnap.shouldCaptureKeyFrame)
        tracker.markKeyFrameCaptured(atSweepDegrees = 0f)

        var q = Quaternion.IDENTITY
        val stepRad = (10.0 * PI / 180.0).toFloat()
        val deltaQ = Quaternion.fromAngularVelocity(0f, stepRad, 0f, 1f)
        var capturedAngles = mutableListOf(0f)
        var lastSnap = startSnap

        for (step in 1..36) {
            q = (q * deltaQ).normalized()
            val ts = step * 500_000_000L // 20 deg/s comfortable pan speed
            lastSnap = tracker.updateWithOrientation(q, ts)
            if (lastSnap.shouldCaptureKeyFrame) {
                capturedAngles += lastSnap.sweepDegrees
                tracker.markKeyFrameCaptured(atSweepDegrees = lastSnap.sweepDegrees)
            }
        }

        assertEquals(PanoramaSweepDirection.LEFT_TO_RIGHT, lastSnap.direction)
        assertEquals(360f, lastSnap.sweepDegrees, 1.5f)
        assertTrue("360° sweep should complete cleanly", lastSnap.isSweepComplete)
        assertFalse("20 deg/s pan should not flag too fast", lastSnap.isPanningTooFast)
        assertTrue(
            "Expected ~18-21 keyframes for 360° at 18° steps, got ${capturedAngles.size}",
            capturedAngles.size in 17..22,
        )
    }

    @Test
    fun `right to left sweep locks negative direction and flags excessive pan speed`() {
        val tracker = PanoramaMotionTracker(GyroRingBuffer())
        tracker.start(
            maxSweepDegrees = 180f,
            horizontalFovDegrees = 60f,
            startTimestampNs = 0L,
            initialOrientation = Quaternion.IDENTITY,
        )
        tracker.markKeyFrameCaptured(0f)

        // Pan -12° in 100ms = 120 deg/s (too fast!).
        val fastRad = (-12.0 * PI / 180.0).toFloat()
        val qFast = Quaternion.fromAngularVelocity(0f, fastRad, 0f, 1f)
        val snap = tracker.updateWithOrientation(qFast, 100_000_000L)

        assertEquals(PanoramaSweepDirection.RIGHT_TO_LEFT, snap.direction)
        assertEquals(12f, snap.sweepDegrees, 0.5f)
        assertTrue("120 deg/s pan must warn too fast", snap.isPanningTooFast)
    }
}
