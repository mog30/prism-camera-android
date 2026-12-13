package com.mog30.prismcamera.core.camera.capability

import kotlin.math.abs

enum class SlowMotionRatio(
    val label: String,
    val slowdownFactor: Int,
    val minRequiredFps: Int,
) {
    QUARTER_X(label = "1/4x", slowdownFactor = 4, minRequiredFps = 120),
    EIGHTH_X(label = "1/8x", slowdownFactor = 8, minRequiredFps = 240),
}

enum class SlowMotionFpsMode {
    AUTO,
    MANUAL,
}

data class HighSpeedVideoProfile(
    val size: CameraSize,
    val fpsRanges: List<IntRange>,
) {
    val maxFps: Int
        get() = fpsRanges.maxOfOrNull { it.last } ?: 0

    val availableCaptureFps: List<Int>
        get() = fpsRanges
            .map { it.last }
            .distinct()
            .sorted()

    /**
     * Selects the best fixed-rate FPS range for active high-speed recording (`targetFps..targetFps`).
     */
    fun recordFpsRangeFor(targetFps: Int): IntRange? {
        if (fpsRanges.isEmpty()) return null
        fpsRanges.firstOrNull { it.first == targetFps && it.last == targetFps }
            ?.let { return it }
        fpsRanges.filter { it.last == targetFps }
            .minByOrNull { it.last - it.first }
            ?.let { return it }
        return fpsRanges.minByOrNull { abs(it.last - targetFps) }
    }

    /**
     * Selects the best variable preview FPS range (typically `30..targetFps`) for live viewfinder
     * streaming during a [android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession],
     * falling back to [recordFpsRangeFor] when HAL exposes only fixed ranges.
     */
    fun previewFpsRangeFor(targetFps: Int): IntRange? {
        if (fpsRanges.isEmpty()) return null
        val variableMatches = fpsRanges.filter { it.last == targetFps && it.first < it.last }
        if (variableMatches.isNotEmpty()) {
            variableMatches.firstOrNull { it.first == DEFAULT_PLAYBACK_FPS }?.let { return it }
            return variableMatches.minBy { it.first }
        }
        return recordFpsRangeFor(targetFps)
    }

    companion object {
        const val DEFAULT_PLAYBACK_FPS = 30
    }
}

/**
 * Hardware-reported `CONSTRAINED_HIGH_SPEED_VIDEO` capabilities queried from
 * [android.hardware.camera2.params.StreamConfigurationMap.getHighSpeedVideoSizes] and
 * [android.hardware.camera2.params.StreamConfigurationMap.getHighSpeedVideoFpsRangesFor].
 */
data class HighSpeedCapabilities(
    val isSupported: Boolean = false,
    val profiles: List<HighSpeedVideoProfile> = emptyList(),
) {
    val maxSupportedFps: Int
        get() = profiles.maxOfOrNull { it.maxFps } ?: 0

    val supportedRatios: List<SlowMotionRatio>
        get() = if (!isSupported) {
            emptyList()
        } else {
            SlowMotionRatio.entries.filter { maxSupportedFps >= it.minRequiredFps }
        }

    fun supportsRatio(ratio: SlowMotionRatio): Boolean = ratio in supportedRatios

    fun profilesSupportingFps(minFps: Int): List<HighSpeedVideoProfile> =
        profiles.filter { it.maxFps >= minFps }

    fun profileFor(size: CameraSize): HighSpeedVideoProfile? =
        profiles.firstOrNull { it.size == size }

    companion object {
        val UNSUPPORTED = HighSpeedCapabilities()
    }
}

data class SlowMotionSettings(
    val ratio: SlowMotionRatio = SlowMotionRatio.QUARTER_X,
    val fpsMode: SlowMotionFpsMode = SlowMotionFpsMode.AUTO,
    val manualSize: CameraSize? = null,
    val manualTargetFps: Int? = null,
) {
    fun coercedTo(capabilities: HighSpeedCapabilities): SlowMotionSettings {
        if (!capabilities.isSupported || capabilities.supportedRatios.isEmpty()) {
            return SlowMotionSettings()
        }
        val validRatio = if (capabilities.supportsRatio(ratio)) {
            ratio
        } else {
            capabilities.supportedRatios.first()
        }

        val validSize = manualSize?.takeIf { capabilities.profileFor(it) != null }
        val activeProfile = validSize?.let(capabilities::profileFor)
            ?: capabilities.profilesSupportingFps(validRatio.minRequiredFps).firstOrNull()
            ?: capabilities.profiles.firstOrNull()

        val validManualFps = manualTargetFps?.let { requested ->
            activeProfile?.recordFpsRangeFor(requested)?.last
        }

        return copy(
            ratio = validRatio,
            manualSize = validSize,
            manualTargetFps = validManualFps,
        )
    }

    companion object {
        val DEFAULT = SlowMotionSettings()
    }
}

data class ResolvedSlowMotionConfig(
    val size: CameraSize,
    val captureFps: Int,
    val playbackFps: Int,
    val previewFpsRange: IntRange,
    val recordFpsRange: IntRange,
    val ratio: SlowMotionRatio,
) {
    val effectiveSlowdownFactor: Float
        get() = if (playbackFps > 0) captureFps.toFloat() / playbackFps.toFloat() else 1f
}

/**
 * Pure filtering and configuration resolution helpers for Slow-Mo & Super Slow-Mo capture.
 */
object HighSpeedFilter {

    private const val MIN_HIGH_SPEED_FPS = 120
    private const val MIN_PLAYBACK_FPS = 15
    private const val MAX_PLAYBACK_FPS = 60

    fun buildProfiles(
        sizesWithRanges: List<Pair<CameraSize, List<IntRange>>>,
    ): List<HighSpeedVideoProfile> {
        return sizesWithRanges
            .mapNotNull { (size, rawRanges) ->
                val validRanges = rawRanges
                    .filter { it.first > 0 && it.last >= it.first && it.last >= MIN_HIGH_SPEED_FPS }
                    .distinct()
                    .sortedWith(compareBy<IntRange> { it.last }.thenBy { it.first })
                if (validRanges.isEmpty()) {
                    null
                } else {
                    HighSpeedVideoProfile(size = size, fpsRanges = validRanges)
                }
            }
            .distinctBy { it.size }
            .sortedByDescending { it.size.area }
    }

    fun effectiveCapabilities(
        logical: LogicalCameraInfo,
        activeLens: PhysicalLensInfo,
    ): HighSpeedCapabilities {
        if (activeLens.highSpeedCapabilities.isSupported) {
            return activeLens.highSpeedCapabilities
        }
        if (
            logical.highSpeedCapabilities.isSupported &&
            activeLens.physicalCameraId == logical.defaultLens.physicalCameraId
        ) {
            return logical.highSpeedCapabilities
        }
        return HighSpeedCapabilities.UNSUPPORTED
    }

    /**
     * Resolves exact high-speed size, capture FPS, playback FPS, and preview/record FPS ranges
     * strictly from HAL-reported [capabilities].
     */
    fun resolveConfig(
        settings: SlowMotionSettings,
        capabilities: HighSpeedCapabilities,
    ): ResolvedSlowMotionConfig? {
        if (!capabilities.isSupported || capabilities.profiles.isEmpty()) return null
        val coerced = settings.coercedTo(capabilities)

        val chosenProfile: HighSpeedVideoProfile
        val desiredFps: Int

        when (coerced.fpsMode) {
            SlowMotionFpsMode.AUTO -> {
                val targetMinFps = coerced.ratio.minRequiredFps
                // Prefer the highest-resolution profile that achieves the ratio's target capture FPS
                // (e.g., 1080p@120fps for 1/4x, 1080p/720p@240fps for 1/8x).
                val eligible = capabilities.profilesSupportingFps(targetMinFps)
                chosenProfile = eligible.firstOrNull() ?: capabilities.profiles.first()
                desiredFps = if (targetMinFps in chosenProfile.availableCaptureFps) {
                    targetMinFps
                } else {
                    chosenProfile.availableCaptureFps.firstOrNull { it >= targetMinFps }
                        ?: chosenProfile.maxFps
                }
            }

            SlowMotionFpsMode.MANUAL -> {
                chosenProfile = coerced.manualSize?.let(capabilities::profileFor)
                    ?: capabilities.profilesSupportingFps(coerced.ratio.minRequiredFps).firstOrNull()
                    ?: capabilities.profiles.first()
                desiredFps = coerced.manualTargetFps
                    ?: chosenProfile.availableCaptureFps.firstOrNull { it >= coerced.ratio.minRequiredFps }
                    ?: chosenProfile.maxFps
            }
        }

        val recordRange = chosenProfile.recordFpsRangeFor(desiredFps) ?: return null
        val captureFps = recordRange.last
        val previewRange = chosenProfile.previewFpsRangeFor(captureFps) ?: recordRange
        val playbackFps = (captureFps / coerced.ratio.slowdownFactor)
            .coerceIn(MIN_PLAYBACK_FPS, MAX_PLAYBACK_FPS)

        return ResolvedSlowMotionConfig(
            size = chosenProfile.size,
            captureFps = captureFps,
            playbackFps = playbackFps,
            previewFpsRange = previewRange,
            recordFpsRange = recordRange,
            ratio = coerced.ratio,
        )
    }
}
