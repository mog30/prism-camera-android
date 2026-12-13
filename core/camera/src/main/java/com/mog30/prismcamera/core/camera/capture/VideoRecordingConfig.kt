package com.mog30.prismcamera.core.camera.capture

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HighSpeedFilter
import com.mog30.prismcamera.core.camera.capability.HyperlapseSettings
import com.mog30.prismcamera.core.camera.capability.HyperlapseSpeed
import com.mog30.prismcamera.core.camera.capability.LogicalCameraInfo
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.capability.UltraHighResFilter
import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import kotlin.math.roundToInt

enum class VideoCodec {
    H264,
    HEVC,
}

data class VideoRecordingSpec(
    val size: CameraSize,
    val targetFps: Int,
    val videoBitrateBps: Int,
    val codec: VideoCodec,
    val orientationHintDegrees: Int,
    val recordAudio: Boolean,
    val sensorPixelMode: SensorPixelMode = SensorPixelMode.DEFAULT,
    val playbackFps: Int = targetFps,
    val isSlowMotion: Boolean = false,
    val slowdownLabel: String? = null,
    val hyperlapseCaptureFps: Double? = null,
    val hyperlapseSpeedMultiplier: Int? = null,
    val audioBitrateBps: Int = DEFAULT_AUDIO_BITRATE_BPS,
    val audioSampleRateHz: Int = DEFAULT_AUDIO_SAMPLE_RATE_HZ,
) {
    companion object {
        const val DEFAULT_AUDIO_BITRATE_BPS = 192_000
        const val DEFAULT_AUDIO_SAMPLE_RATE_HZ = 48_000
    }
}

/**
 * Pure calculator deriving MediaRecorder configuration strictly from HAL-reported video profiles.
 */
object VideoRecordingConfigCalculator {

    private const val DEFAULT_TARGET_FPS = 30
    private const val H264_BITS_PER_PIXEL_FRAME = 0.16
    private const val HEVC_BITS_PER_PIXEL_FRAME = 0.11
    private const val MIN_VIDEO_BITRATE_BPS = 8_000_000
    private const val MAX_VIDEO_BITRATE_BPS = 120_000_000
    private const val UHD_4K_WIDTH = 3840
    private const val UHD_4K_HEIGHT = 2160

    fun selectCodec(size: CameraSize): VideoCodec =
        if (size.width > UHD_4K_WIDTH || size.height > UHD_4K_HEIGHT) {
            VideoCodec.HEVC
        } else {
            VideoCodec.H264
        }

    fun computeBitrateBps(
        size: CameraSize,
        targetFps: Int,
        codec: VideoCodec,
    ): Int {
        val safeFps = targetFps.coerceAtLeast(1)
        val bpp = when (codec) {
            VideoCodec.H264 -> H264_BITS_PER_PIXEL_FRAME
            VideoCodec.HEVC -> HEVC_BITS_PER_PIXEL_FRAME
        }
        val rawBitrate = size.area.toDouble() * safeFps.toDouble() * bpp
        return rawBitrate
            .roundToInt()
            .coerceIn(MIN_VIDEO_BITRATE_BPS, MAX_VIDEO_BITRATE_BPS)
    }

    fun buildSpec(
        logicalCamera: LogicalCameraInfo,
        proSettings: ProCameraSettings,
        deviceClockwiseDegrees: Int,
        recordAudio: Boolean,
        activeLens: PhysicalLensInfo = logicalCamera.defaultLens,
    ): VideoRecordingSpec? {
        val effectiveHighRes = UltraHighResFilter.effectiveCapabilities(logicalCamera, activeLens)
        val useHighResVideo = proSettings.isHighResEnabled && effectiveHighRes.supportsHighResVideo

        val profile = if (useHighResVideo) {
            proSettings.videoResolution?.let(effectiveHighRes::videoProfileFor)
                ?: effectiveHighRes.defaultHighResVideoProfile()
        } else {
            val caps = logicalCamera.proCapabilities
            proSettings.videoResolution?.let(caps::videoProfileFor)
                ?: caps.defaultVideoProfile()
        } ?: return null

        val desiredFps = proSettings.videoTargetFps ?: DEFAULT_TARGET_FPS
        val resolvedFps = profile.bestFpsRangeFor(desiredFps)?.last
            ?: profile.maxSupportedFps.coerceAtLeast(1)
        val codec = selectCodec(profile.size)
        val bitrate = computeBitrateBps(profile.size, resolvedFps, codec)
        val orientationHint = OrientationCalculator.computeJpegOrientation(
            sensorOrientationDegrees = logicalCamera.sensorOrientation,
            deviceClockwiseDegrees = deviceClockwiseDegrees,
            facing = logicalCamera.facing,
        )

        return VideoRecordingSpec(
            size = profile.size,
            targetFps = resolvedFps,
            videoBitrateBps = bitrate,
            codec = codec,
            orientationHintDegrees = orientationHint,
            recordAudio = recordAudio,
            sensorPixelMode = if (useHighResVideo) {
                SensorPixelMode.MAXIMUM_RESOLUTION
            } else {
                SensorPixelMode.DEFAULT
            },
        )
    }

    /**
     * Builds a constrained high-speed Slow-Mo [VideoRecordingSpec] (1/4x or 1/8x) strictly from
     * HAL-reported [android.hardware.camera2.params.StreamConfigurationMap.getHighSpeedVideoSizes].
     * Slow-Mo always records without audio and encodes at [playbackFps] with sensor capture rate
     * [targetFps] so playback slows smoothly in any standard media player.
     */
    fun buildSlowMotionSpec(
        logicalCamera: LogicalCameraInfo,
        slowMotionSettings: SlowMotionSettings,
        deviceClockwiseDegrees: Int,
        activeLens: PhysicalLensInfo = logicalCamera.defaultLens,
    ): VideoRecordingSpec? {
        val hsCaps = HighSpeedFilter.effectiveCapabilities(logicalCamera, activeLens)
        val resolved = HighSpeedFilter.resolveConfig(slowMotionSettings, hsCaps) ?: return null

        val codec = selectCodec(resolved.size)
        val bitrate = computeBitrateBps(resolved.size, resolved.captureFps, codec)
        val orientationHint = OrientationCalculator.computeJpegOrientation(
            sensorOrientationDegrees = logicalCamera.sensorOrientation,
            deviceClockwiseDegrees = deviceClockwiseDegrees,
            facing = logicalCamera.facing,
        )

        return VideoRecordingSpec(
            size = resolved.size,
            targetFps = resolved.captureFps,
            videoBitrateBps = bitrate,
            codec = codec,
            orientationHintDegrees = orientationHint,
            recordAudio = false,
            sensorPixelMode = SensorPixelMode.DEFAULT,
            playbackFps = resolved.playbackFps,
            isSlowMotion = true,
            slowdownLabel = resolved.ratio.label,
        )
    }

    /**
     * Builds a Hyperlapse [VideoRecordingSpec] from HAL-reported video profiles.
     * Always records without audio at a standard 30 FPS output timeline using
     * `MediaRecorder.setCaptureRate(30.0 / speedMultiplier)`.
     */
    fun buildHyperlapseSpec(
        logicalCamera: LogicalCameraInfo,
        hyperlapseSettings: HyperlapseSettings,
        deviceClockwiseDegrees: Int,
    ): VideoRecordingSpec? {
        val profile = logicalCamera.proCapabilities.defaultVideoProfile() ?: return null
        val playbackFps = HyperlapseSpeed.DEFAULT_PLAYBACK_FPS
        val codec = selectCodec(profile.size)
        val bitrate = computeBitrateBps(profile.size, playbackFps, codec)
        val orientationHint = OrientationCalculator.computeJpegOrientation(
            sensorOrientationDegrees = logicalCamera.sensorOrientation,
            deviceClockwiseDegrees = deviceClockwiseDegrees,
            facing = logicalCamera.facing,
        )

        return VideoRecordingSpec(
            size = profile.size,
            targetFps = playbackFps,
            videoBitrateBps = bitrate,
            codec = codec,
            orientationHintDegrees = orientationHint,
            recordAudio = false,
            sensorPixelMode = SensorPixelMode.DEFAULT,
            playbackFps = playbackFps,
            isSlowMotion = false,
            slowdownLabel = hyperlapseSettings.speed.label,
            hyperlapseCaptureFps = hyperlapseSettings.speed.captureRateFps(playbackFps),
            hyperlapseSpeedMultiplier = hyperlapseSettings.speed.multiplier,
        )
    }
}
