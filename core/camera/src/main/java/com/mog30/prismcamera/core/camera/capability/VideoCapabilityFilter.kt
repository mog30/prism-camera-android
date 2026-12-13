package com.mog30.prismcamera.core.camera.capability

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure filtering and matching utilities for Camera2 video resolutions and target FPS ranges.
 */
object VideoCapabilityFilter {

    private const val NANOS_PER_SECOND = 1_000_000_000.0

    /**
     * Computes maximum supported frame rate for a video output size from
     * [android.hardware.camera2.params.StreamConfigurationMap.getOutputMinFrameDuration].
     */
    fun computeMaxFpsForMinDurationNs(
        minFrameDurationNs: Long,
        maxAeFps: Int,
    ): Int {
        val safeMaxAe = maxAeFps.coerceAtLeast(1)
        if (minFrameDurationNs <= 0L) return safeMaxAe
        val rawFps = (NANOS_PER_SECOND / minFrameDurationNs.toDouble()).roundToInt()
        return rawFps.coerceIn(1, safeMaxAe)
    }

    /**
     * Builds sorted [VideoSizeProfile] entries pairing each HAL-reported video size with the
     * subset of [aeFpsRanges] it can sustain according to its minimum frame duration.
     */
    fun buildVideoSizeProfiles(
        sizesWithMinDurationNs: List<Pair<CameraSize, Long>>,
        aeFpsRanges: List<IntRange>,
    ): List<VideoSizeProfile> {
        if (sizesWithMinDurationNs.isEmpty()) return emptyList()
        val distinctRanges = aeFpsRanges
            .filter { it.first > 0 && it.last >= it.first }
            .distinct()
            .sortedWith(compareBy<IntRange> { it.last }.thenByDescending { it.first })

        val maxAeFps = distinctRanges.maxOfOrNull { it.last } ?: 30

        return sizesWithMinDurationNs
            .distinctBy { it.first }
            .sortedByDescending { it.first.area }
            .map { (size, minDurationNs) ->
                val maxFps = computeMaxFpsForMinDurationNs(minDurationNs, maxAeFps)
                val matchingRanges = distinctRanges.filter { it.last <= maxFps }
                val effectiveRanges = matchingRanges.ifEmpty {
                    distinctRanges.minByOrNull { it.last }?.let(::listOf).orEmpty()
                }
                VideoSizeProfile(
                    size = size,
                    maxSupportedFps = maxFps,
                    availableFpsRanges = effectiveRanges,
                )
            }
    }

    /**
     * Picks the best Camera2 `CONTROL_AE_TARGET_FPS_RANGE` for [targetFps]:
     * 1. Exact fixed-rate range `targetFps..targetFps` (ideal for Pro Video).
     * 2. Narrowest variable range whose upper bound equals `targetFps`.
     * 3. Closest available range by upper bound.
     */
    fun selectBestFpsRangeForTarget(
        availableFpsRanges: List<IntRange>,
        targetFps: Int,
    ): IntRange? {
        if (availableFpsRanges.isEmpty()) return null

        availableFpsRanges.firstOrNull { it.first == targetFps && it.last == targetFps }
            ?.let { return it }

        availableFpsRanges
            .filter { it.last == targetFps }
            .minByOrNull { it.last - it.first }
            ?.let { return it }

        return availableFpsRanges.minWith(
            compareBy<IntRange> { abs(it.last - targetFps) }
                .thenBy { it.last - it.first },
        )
    }
}
