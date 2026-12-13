package com.mog30.prismcamera.feature.pro

import kotlin.math.abs

/**
 * Generates clean photographic stepped scales constrained strictly to HAL-reported hardware ranges.
 */
object ProParameterSteps {

    private val STANDARD_ISO_STOPS = listOf(
        25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800,
        1_000, 1_250, 1_600, 2_000, 2_500, 3_200, 4_000, 5_000, 6_400, 8_000,
        10_000, 12_800, 16_000, 20_000, 25_600, 32_000, 51_200,
    )

    private val STANDARD_SHUTTER_STOPS_NS = listOf(
        125_000L, // 1/8000s
        250_000L, // 1/4000s
        500_000L, // 1/2000s
        1_000_000L, // 1/1000s
        2_000_000L, // 1/500s
        4_000_000L, // 1/250s
        8_000_000L, // 1/125s
        10_000_000L, // 1/100s
        16_666_667L, // 1/60s
        20_000_000L, // 1/50s
        33_333_333L, // 1/30s
        41_666_667L, // 1/24s
        66_666_667L, // 1/15s
        125_000_000L, // 1/8s
        250_000_000L, // 1/4s
        500_000_000L, // 1/2s
        1_000_000_000L, // 1s
        2_000_000_000L, // 2s
        4_000_000_000L, // 4s
        8_000_000_000L, // 8s
        15_000_000_000L, // 15s
        30_000_000_000L, // 30s
    )

    fun isoStepsFor(range: IntRange?): List<Int> {
        if (range == null || range.first > range.last) return emptyList()
        return buildSet {
            add(range.first)
            STANDARD_ISO_STOPS.filterTo(this) { it in range }
            add(range.last)
        }.sorted()
    }

    fun shutterStepsFor(rangeNs: LongRange?, isVideoMode: Boolean): List<Long> {
        if (rangeNs == null || rangeNs.first > rangeNs.last) return emptyList()
        // In Pro Video cap slowest selectable stop to 1/15s (67ms) so preview/recording stays usable.
        val effectiveMax = if (isVideoMode) {
            minOf(rangeNs.last, 66_666_667L).coerceAtLeast(rangeNs.first)
        } else {
            rangeNs.last
        }
        val effectiveRange = rangeNs.first..effectiveMax
        return buildSet {
            add(effectiveRange.first)
            STANDARD_SHUTTER_STOPS_NS.filterTo(this) { it in effectiveRange }
            add(effectiveRange.last)
        }.sorted()
    }

    fun <T : Comparable<T>> nearestIndex(steps: List<T>, value: T, distance: (T, T) -> Double): Int {
        if (steps.isEmpty()) return 0
        var bestIdx = 0
        var bestDist = Double.MAX_VALUE
        steps.forEachIndexed { index, step ->
            val d = abs(distance(step, value))
            if (d < bestDist) {
                bestDist = d
                bestIdx = index
            }
        }
        return bestIdx
    }
}
