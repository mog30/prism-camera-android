package com.mog30.prismcamera.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighSpeedFilterTest {

    private val fhd = CameraSize(1920, 1080)
    private val hd = CameraSize(1280, 720)

    private val sampleCaps = HighSpeedCapabilities(
        isSupported = true,
        profiles = HighSpeedFilter.buildProfiles(
            listOf(
                hd to listOf(30..120, 120..120, 30..240, 240..240),
                fhd to listOf(30..120, 120..120),
            ),
        ),
    )

    @Test
    fun buildProfiles_sortsByDescendingAreaAndSeparatesPreviewAndRecordRanges() {
        assertEquals(listOf(fhd, hd), sampleCaps.profiles.map { it.size })
        assertEquals(240, sampleCaps.maxSupportedFps)
        assertEquals(listOf(SlowMotionRatio.QUARTER_X, SlowMotionRatio.EIGHTH_X), sampleCaps.supportedRatios)

        val hdProfile = sampleCaps.profileFor(hd)!!
        assertEquals(30..240, hdProfile.previewFpsRangeFor(240))
        assertEquals(240..240, hdProfile.recordFpsRangeFor(240))
    }

    @Test
    fun supportedRatios_disablesEighthXWhenHardwareCapsAt120Fps() {
        val caps120Only = HighSpeedCapabilities(
            isSupported = true,
            profiles = HighSpeedFilter.buildProfiles(
                listOf(fhd to listOf(30..120, 120..120)),
            ),
        )

        assertTrue(caps120Only.supportsRatio(SlowMotionRatio.QUARTER_X))
        assertFalse(caps120Only.supportsRatio(SlowMotionRatio.EIGHTH_X))
        assertEquals(listOf(SlowMotionRatio.QUARTER_X), caps120Only.supportedRatios)
    }

    @Test
    fun resolveConfig_autoModePicksLargestEligibleProfileForQuarterAndEighthSlowMo() {
        val quarter = HighSpeedFilter.resolveConfig(
            settings = SlowMotionSettings(
                ratio = SlowMotionRatio.QUARTER_X,
                fpsMode = SlowMotionFpsMode.AUTO,
            ),
            capabilities = sampleCaps,
        )
        assertNotNull(quarter)
        assertEquals(fhd, quarter!!.size)
        assertEquals(120, quarter.captureFps)
        assertEquals(30, quarter.playbackFps)
        assertEquals(30..120, quarter.previewFpsRange)
        assertEquals(120..120, quarter.recordFpsRange)
        assertEquals(4f, quarter.effectiveSlowdownFactor, 0.01f)

        val eighth = HighSpeedFilter.resolveConfig(
            settings = SlowMotionSettings(
                ratio = SlowMotionRatio.EIGHTH_X,
                fpsMode = SlowMotionFpsMode.AUTO,
            ),
            capabilities = sampleCaps,
        )
        assertNotNull(eighth)
        assertEquals(hd, eighth!!.size)
        assertEquals(240, eighth.captureFps)
        assertEquals(30, eighth.playbackFps)
        assertEquals(30..240, eighth.previewFpsRange)
        assertEquals(240..240, eighth.recordFpsRange)
        assertEquals(8f, eighth.effectiveSlowdownFactor, 0.01f)
    }

    @Test
    fun resolveConfig_manualModeHonorsExplicitSizeAndFpsAndCoercesOnDowngrade() {
        val manual = HighSpeedFilter.resolveConfig(
            settings = SlowMotionSettings(
                ratio = SlowMotionRatio.QUARTER_X,
                fpsMode = SlowMotionFpsMode.MANUAL,
                manualSize = hd,
                manualTargetFps = 240,
            ),
            capabilities = sampleCaps,
        )
        assertNotNull(manual)
        assertEquals(hd, manual!!.size)
        assertEquals(240, manual.captureFps)
        assertEquals(60, manual.playbackFps) // 240 / 4 = 60fps smooth 1/4x playback

        val caps120Only = HighSpeedCapabilities(
            isSupported = true,
            profiles = HighSpeedFilter.buildProfiles(listOf(fhd to listOf(30..120, 120..120))),
        )
        val downgraded = SlowMotionSettings(
            ratio = SlowMotionRatio.EIGHTH_X,
            fpsMode = SlowMotionFpsMode.MANUAL,
            manualSize = hd,
            manualTargetFps = 240,
        ).coercedTo(caps120Only)

        assertEquals(SlowMotionRatio.QUARTER_X, downgraded.ratio)
        assertEquals(null, downgraded.manualSize)
        assertEquals(120, downgraded.manualTargetFps)
    }
}
