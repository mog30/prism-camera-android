package com.mog30.prismcamera.core.camera.capability

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoCapabilityFilterTest {

    @Test
    fun computeMaxFpsForMinDurationNs_handlesCommonFrameDurationsWithoutOffByOne() {
        assertEquals(60, VideoCapabilityFilter.computeMaxFpsForMinDurationNs(16_666_667L, 60))
        assertEquals(30, VideoCapabilityFilter.computeMaxFpsForMinDurationNs(33_333_334L, 60))
        assertEquals(24, VideoCapabilityFilter.computeMaxFpsForMinDurationNs(41_666_667L, 60))
        assertEquals(60, VideoCapabilityFilter.computeMaxFpsForMinDurationNs(0L, 60))
    }

    @Test
    fun buildVideoSizeProfiles_filtersRangesPerSizeAndSortsByArea() {
        val uhd = CameraSize(3840, 2160)
        val fhd = CameraSize(1920, 1080)
        val aeRanges = listOf(15..30, 24..24, 30..30, 30..60, 60..60)

        val profiles = VideoCapabilityFilter.buildVideoSizeProfiles(
            sizesWithMinDurationNs = listOf(
                fhd to 16_666_667L, // up to 60 fps
                uhd to 33_333_334L, // up to 30 fps
            ),
            aeFpsRanges = aeRanges,
        )

        assertEquals(listOf(uhd, fhd), profiles.map { it.size })
        assertEquals(30, profiles[0].maxSupportedFps)
        assertEquals(listOf(24, 30), profiles[0].availableTargetFps)

        assertEquals(60, profiles[1].maxSupportedFps)
        assertEquals(listOf(24, 30, 60), profiles[1].availableTargetFps)
    }

    @Test
    fun selectBestFpsRangeForTarget_prefersFixedRateThenNarrowestRange() {
        val ranges = listOf(15..30, 24..30, 30..30, 30..60, 60..60)
        assertEquals(60..60, VideoCapabilityFilter.selectBestFpsRangeForTarget(ranges, 60))
        assertEquals(30..30, VideoCapabilityFilter.selectBestFpsRangeForTarget(ranges, 30))

        val variableOnly = listOf(15..30, 24..30)
        assertEquals(24..30, VideoCapabilityFilter.selectBestFpsRangeForTarget(variableOnly, 30))
    }
}
