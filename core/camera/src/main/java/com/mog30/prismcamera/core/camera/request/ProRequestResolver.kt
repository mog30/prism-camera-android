package com.mog30.prismcamera.core.camera.request

import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.ResolvedSlowMotionConfig
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities

/**
 * Fully resolved, hardware-clamped CaptureRequest parameters produced from [CaptureSessionMode],
 * user [ProCameraSettings], hardware [ProCapabilities], [UltraHighResCapabilities], and
 * [LiveCameraTelemetry].
 */
data class ResolvedCaptureParams(
    val isVideoMode: Boolean = false,
    val isHighSpeedMode: Boolean = false,
    val useManualAe: Boolean = false,
    val manualIso: Int? = null,
    val manualExposureTimeNs: Long? = null,
    val exposureCompensationIndex: Int = 0,
    val useManualFocus: Boolean = false,
    val manualFocusDistanceDiopters: Float? = null,
    val useManualWhiteBalance: Boolean = false,
    val whiteBalanceGains: WbChannelGains? = null,
    val targetFpsRange: IntRange? = null,
    val previewSensorPixelMode: SensorPixelMode = SensorPixelMode.DEFAULT,
    val captureSensorPixelMode: SensorPixelMode = SensorPixelMode.DEFAULT,
    val disableHalEis: Boolean = false,
) {
    val usesHighResCapture: Boolean
        get() = captureSensorPixelMode == SensorPixelMode.MAXIMUM_RESOLUTION

    companion object {
        val AUTO = ResolvedCaptureParams()
    }
}

/**
 * Resolves precedence and hardware constraints between Auto, Manual, and Ultra High-Res pipelines.
 */
object ProRequestResolver {

    private const val DEFAULT_FALLBACK_ISO = 200
    private const val DEFAULT_FALLBACK_EXPOSURE_NS = 16_666_667L // ~1/60s
    private const val DEFAULT_VIDEO_TARGET_FPS = 30
    private const val NANOS_PER_SECOND = 1_000_000_000L

    fun resolve(
        mode: CaptureSessionMode,
        settings: ProCameraSettings,
        capabilities: ProCapabilities,
        telemetry: LiveCameraTelemetry = LiveCameraTelemetry(),
        ultraHighRes: UltraHighResCapabilities = UltraHighResCapabilities.UNSUPPORTED,
        slowMotionConfig: ResolvedSlowMotionConfig? = null,
        isRecordingActive: Boolean = false,
        isSuperSteadyEnabled: Boolean = false,
    ): ResolvedCaptureParams {
        if (mode == CaptureSessionMode.SLOW_MOTION) {
            val hsFpsRange = if (isRecordingActive) {
                slowMotionConfig?.recordFpsRange
            } else {
                slowMotionConfig?.previewFpsRange
            }
            return ResolvedCaptureParams(
                isVideoMode = true,
                isHighSpeedMode = true,
                targetFpsRange = hsFpsRange,
                previewSensorPixelMode = SensorPixelMode.DEFAULT,
                captureSensorPixelMode = SensorPixelMode.DEFAULT,
                disableHalEis = false,
            )
        }

        if (
            mode == CaptureSessionMode.PORTRAIT_PHOTO ||
            mode == CaptureSessionMode.NIGHT ||
            mode == CaptureSessionMode.ASTRO ||
            mode == CaptureSessionMode.PANORAMA ||
            mode == CaptureSessionMode.PANORAMA_360
        ) {
            return ResolvedCaptureParams(
                previewSensorPixelMode = SensorPixelMode.DEFAULT,
                captureSensorPixelMode = SensorPixelMode.DEFAULT,
            )
        }

        if (mode == CaptureSessionMode.PORTRAIT_VIDEO || mode == CaptureSessionMode.HYPERLAPSE) {
            val defaultFps = capabilities.defaultVideoProfile()?.bestFpsRangeFor(DEFAULT_VIDEO_TARGET_FPS)
            return ResolvedCaptureParams(
                isVideoMode = true,
                targetFpsRange = defaultFps,
                previewSensorPixelMode = SensorPixelMode.DEFAULT,
                captureSensorPixelMode = SensorPixelMode.DEFAULT,
                disableHalEis = mode == CaptureSessionMode.HYPERLAPSE && isSuperSteadyEnabled,
            )
        }

        val isVideoMode = mode == CaptureSessionMode.PRO_VIDEO
        val highResPhotoActive = !isVideoMode && settings.isHighResEnabled && ultraHighRes.supportsHighResPhoto
        val highResVideoActive = isVideoMode && settings.isHighResEnabled && ultraHighRes.supportsHighResVideo

        val previewPixelMode = if (highResVideoActive) {
            SensorPixelMode.MAXIMUM_RESOLUTION
        } else {
            SensorPixelMode.DEFAULT
        }
        val capturePixelMode = if (highResPhotoActive || highResVideoActive) {
            SensorPixelMode.MAXIMUM_RESOLUTION
        } else {
            SensorPixelMode.DEFAULT
        }

        if (mode == CaptureSessionMode.AUTO_PHOTO) {
            return ResolvedCaptureParams(
                previewSensorPixelMode = previewPixelMode,
                captureSensorPixelMode = capturePixelMode,
            )
        }

        // 1. Video FPS target range (only enforced in PRO_VIDEO mode).
        val targetFpsRange = if (isVideoMode) {
            val videoProfile = if (highResVideoActive) {
                settings.videoResolution?.let(ultraHighRes::videoProfileFor)
                    ?: ultraHighRes.defaultHighResVideoProfile()
            } else {
                settings.videoResolution?.let(capabilities::videoProfileFor)
                    ?: capabilities.defaultVideoProfile()
            }
            val desiredFps = settings.videoTargetFps ?: DEFAULT_VIDEO_TARGET_FPS
            videoProfile?.bestFpsRangeFor(desiredFps)
        } else {
            null
        }

        // 2. Exposure (AE Auto + EV vs Manual AE ISO & Shutter).
        val useManualAe = capabilities.supportsManualExposure && settings.isManualExposure
        val manualIso: Int?
        val manualExposureNs: Long?
        val evIndex: Int

        if (useManualAe) {
            val isoRange = capabilities.isoRange!!
            val expRange = capabilities.exposureTimeRangeNs!!

            val baseIso = settings.iso ?: telemetry.iso ?: DEFAULT_FALLBACK_ISO
            manualIso = baseIso.coerceIn(isoRange.first, isoRange.last)

            val fallbackExp = telemetry.exposureTimeNs ?: DEFAULT_FALLBACK_EXPOSURE_NS
            val cappedFallbackExp = if (targetFpsRange != null && targetFpsRange.last > 0) {
                minOf(fallbackExp, NANOS_PER_SECOND / targetFpsRange.last)
            } else {
                fallbackExp
            }
            val baseExp = settings.exposureTimeNs ?: cappedFallbackExp
            manualExposureNs = baseExp.coerceIn(expRange.first, expRange.last)

            // EV compensation only applies when AE is active; zero out under Manual AE.
            evIndex = 0
        } else {
            manualIso = null
            manualExposureNs = null
            evIndex = if (capabilities.supportsExposureCompensation) {
                settings.exposureCompensationIndex.coerceIn(
                    capabilities.aeCompensationRange.first,
                    capabilities.aeCompensationRange.last,
                )
            } else {
                0
            }
        }

        // 3. Focus (Continuous AF vs Manual Focus diopters).
        val requestedFocus = settings.focusDistanceDiopters
        val useManualFocus = capabilities.supportsManualFocus && requestedFocus != null
        val focusDiopters = if (useManualFocus) {
            requestedFocus.coerceIn(0f, capabilities.minFocusDistanceDiopters)
        } else {
            null
        }

        // 4. White Balance (Auto AWB vs Manual Kelvin RGGB gains).
        val requestedWb = settings.whiteBalanceKelvin
        val useManualWb = capabilities.supportsManualWhiteBalance && requestedWb != null
        val wbGains = if (useManualWb) {
            ColorTemperatureConverter.kelvinToGains(requestedWb)
        } else {
            null
        }

        return ResolvedCaptureParams(
            isVideoMode = isVideoMode,
            useManualAe = useManualAe,
            manualIso = manualIso,
            manualExposureTimeNs = manualExposureNs,
            exposureCompensationIndex = evIndex,
            useManualFocus = useManualFocus,
            manualFocusDistanceDiopters = focusDiopters,
            useManualWhiteBalance = useManualWb,
            whiteBalanceGains = wbGains,
            targetFpsRange = targetFpsRange,
            previewSensorPixelMode = previewPixelMode,
            captureSensorPixelMode = capturePixelMode,
            disableHalEis = isVideoMode && isSuperSteadyEnabled,
        )
    }
}
