package com.mog30.prismcamera.core.camera.capability

/**
 * Supported Hyperlapse acceleration speeds relative to a standard 30 FPS output timeline.
 */
enum class HyperlapseSpeed(
    val multiplier: Int,
    val label: String,
) {
    X4(4, "4x"),
    X8(8, "8x"),
    X16(16, "16x"),
    X30(30, "30x"),
    ;

    fun captureRateFps(playbackFps: Int = DEFAULT_PLAYBACK_FPS): Double =
        playbackFps.coerceAtLeast(1).toDouble() / multiplier.toDouble()

    fun frameIntervalNs(playbackFps: Int = DEFAULT_PLAYBACK_FPS): Long =
        (1_000_000_000L * multiplier.toLong()) / playbackFps.coerceAtLeast(1).toLong()

    fun outputDurationMs(realElapsedMs: Long): Long =
        (realElapsedMs / multiplier.toLong()).coerceAtLeast(0L)

    companion object {
        const val DEFAULT_PLAYBACK_FPS = 30
    }
}

data class HyperlapseSettings(
    val speed: HyperlapseSpeed = HyperlapseSpeed.X8,
    val stabilizeTrajectory: Boolean = true,
) {
    companion object {
        val DEFAULT = HyperlapseSettings()
    }
}
