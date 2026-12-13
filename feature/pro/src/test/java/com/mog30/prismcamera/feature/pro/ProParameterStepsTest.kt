package com.mog30.prismcamera.feature.pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProParameterStepsTest {

    @Test
    fun isoStepsFor_staysStrictlyWithinHardwareRangeAndIncludesEndpoints() {
        val steps = ProParameterSteps.isoStepsFor(55..3_200)
        assertEquals(55, steps.first())
        assertEquals(3_200, steps.last())
        assertTrue(steps.all { it in 55..3_200 })
        assertTrue(steps.contains(100))
        assertTrue(steps.contains(800))
    }

    @Test
    fun shutterStepsFor_capsProVideoToUsableMinimumFramerate() {
        val fullRange = 100_000L..10_000_000_000L // 1/10000s .. 10s
        val photoSteps = ProParameterSteps.shutterStepsFor(fullRange, isVideoMode = false)
        val videoSteps = ProParameterSteps.shutterStepsFor(fullRange, isVideoMode = true)

        assertEquals(10_000_000_000L, photoSteps.last())
        assertTrue(videoSteps.last() <= 66_666_667L)
        assertTrue(videoSteps.contains(16_666_667L)) // 1/60s
    }

    @Test
    fun nearestIndex_picksClosestStep() {
        val steps = listOf(100, 200, 400, 800)
        assertEquals(1, ProParameterSteps.nearestIndex(steps, 180) { a, b -> (a - b).toDouble() })
        assertEquals(2, ProParameterSteps.nearestIndex(steps, 410) { a, b -> (a - b).toDouble() })
    }
}
