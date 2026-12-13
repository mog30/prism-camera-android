package com.mog30.prismcamera.core.sensors.stabilization

import org.junit.Assert.assertTrue
import org.junit.Test

class HyperlapseSmoothingTest {

    @Test
    fun `hyperlapse smoothing time constant scales monotonically with speed and respects upper cap`() {
        val base = 0.24f
        val tau1 = StabilizationMotionFilter.hyperlapseSmoothingTauSec(base, 1)
        val tau4 = StabilizationMotionFilter.hyperlapseSmoothingTauSec(base, 4)
        val tau8 = StabilizationMotionFilter.hyperlapseSmoothingTauSec(base, 8)
        val tau16 = StabilizationMotionFilter.hyperlapseSmoothingTauSec(base, 16)
        val tau30 = StabilizationMotionFilter.hyperlapseSmoothingTauSec(base, 30)

        assertTrue(tau1 == base)
        assertTrue(tau4 > tau1)
        assertTrue(tau8 > tau4)
        assertTrue(tau16 > tau8)
        assertTrue(tau30 >= tau16)
        assertTrue(tau30 <= StabilizationMotionFilter.MAX_HYPERLAPSE_TAU_SEC)
    }
}
