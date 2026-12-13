package com.mog30.prismcamera.core.camera.session

import com.mog30.prismcamera.core.camera.capability.TimestampSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class FrameTimingStoreTest {

    @Test
    fun findForSurfaceTimestamp_matchesExactAndWithinToleranceAndAlignsClock() {
        val store = FrameTimingStore(capacity = 16)
        val offsetNs = 5_000_000_000L

        store.record(
            sensorTimestampNs = 100_000_000L,
            timestampSource = TimestampSource.UNKNOWN,
            clockOffsetToRealtimeNs = offsetNs,
            exposureTimeNs = 8_000_000L,
            rollingShutterSkewNs = 14_000_000L,
            zoomRatio = 1f,
            activePhysicalCameraId = "2",
        )
        store.record(
            sensorTimestampNs = 133_333_333L,
            timestampSource = TimestampSource.REALTIME,
            clockOffsetToRealtimeNs = offsetNs,
            exposureTimeNs = 10_000_000L,
            rollingShutterSkewNs = 15_000_000L,
            zoomRatio = 2f,
            activePhysicalCameraId = "3",
        )

        val exact = store.findForSurfaceTimestamp(100_000_000L)
        assertNotNull(exact)
        assertEquals(100_000_000L + offsetNs, exact!!.alignedSensorTimestampNs)
        assertEquals(14_000_000L, exact.rollingShutterSkewNs)

        val nearMatch = store.findForSurfaceTimestamp(133_500_000L) // +166us jitter
        assertNotNull(nearMatch)
        assertEquals(133_333_333L, nearMatch!!.alignedSensorTimestampNs)
        assertEquals("3", nearMatch.activePhysicalCameraId)
    }

    @Test
    fun record_wrapsAroundCleanlyWithoutDroppingRecentFrames() {
        val store = FrameTimingStore(capacity = 8)
        for (i in 1..20) {
            store.record(
                sensorTimestampNs = i * 33_000_000L,
                timestampSource = TimestampSource.REALTIME,
                clockOffsetToRealtimeNs = 0L,
                exposureTimeNs = 8_000_000L,
                rollingShutterSkewNs = 12_000_000L,
                zoomRatio = 1f,
                activePhysicalCameraId = "0",
            )
        }

        assertEquals(8, store.size)
        val latest = store.findForSurfaceTimestamp(20 * 33_000_000L)
        assertNotNull(latest)
        assertEquals(20 * 33_000_000L, latest!!.sensorTimestampNs)
    }
}
