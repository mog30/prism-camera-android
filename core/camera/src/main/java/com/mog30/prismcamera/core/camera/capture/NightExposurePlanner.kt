package com.mog30.prismcamera.core.camera.capture

import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.SizeSelector
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.LiveCameraTelemetry
import kotlin.math.roundToInt

enum class NightBracketRole {
    UNDEREXPOSED_HIGHLIGHTS,
    REFERENCE_BASE,
    LONG_SHADOWS,
    ASTRO_LONG,
}

data class ExposureFramePlan(
    val index: Int,
    val role: NightBracketRole,
    val exposureTimeNs: Long?,
    val iso: Int?,
    val evCompensationSteps: Int = 0,
    val useManualAe: Boolean,
)

data class MultiFrameCapturePlan(
    val mode: CaptureSessionMode,
    val frames: List<ExposureFramePlan>,
    val estimatedTotalDurationMs: Long,
)

/**
 * Pure dynamic exposure bracketing planner for Night Mode and Astrophotography.
 * Every exposure duration, ISO, and EV step is strictly bounded by hardware-reported
 * [ProCapabilities] (zero hardcoded device assumptions).
 */
object NightExposurePlanner {

    const val DEFAULT_NIGHT_FRAMES = 7
    const val MIN_NIGHT_FRAMES = 3
    const val MAX_NIGHT_FRAMES = 12

    const val DEFAULT_ASTRO_FRAMES = 6
    const val MIN_ASTRO_FRAMES = 3
    const val MAX_ASTRO_FRAMES = 16

    const val MAX_HANDHELD_EXPOSURE_NS = 125_000_000L // 1/8s handheld alignment ceiling
    const val DEFAULT_ASTRO_FRAME_EXPOSURE_NS = 4_000_000_000L // 4s per astro sub-exposure
    const val MAX_ASTRO_FRAME_EXPOSURE_NS = 15_000_000_000L // 15s cap to limit star trailing

    private const val DEFAULT_NIGHT_BASE_EXP_NS = 33_333_333L // ~1/30s
    private const val DEFAULT_NIGHT_BASE_ISO = 800
    private const val DEFAULT_ASTRO_ISO = 1200
    private const val FALLBACK_AE_FRAME_MS = 120L
    private const val FRAME_READOUT_OVERHEAD_MS = 35L

    private const val MAX_BURST_YUV_WIDTH = 4080
    private const val MAX_BURST_YUV_HEIGHT = 3072

    fun buildNightPlan(
        capabilities: ProCapabilities,
        telemetry: LiveCameraTelemetry = LiveCameraTelemetry(),
        frameCount: Int = DEFAULT_NIGHT_FRAMES,
    ): MultiFrameCapturePlan {
        val count = frameCount.coerceIn(MIN_NIGHT_FRAMES, MAX_NIGHT_FRAMES)
        val underCount = 1
        val remaining = count - underCount
        val refCount = (remaining + 1) / 2
        val longCount = remaining - refCount

        val frames = ArrayList<ExposureFramePlan>(count)
        if (capabilities.supportsManualExposure) {
            val isoRange = capabilities.isoRange!!
            val expRange = capabilities.exposureTimeRangeNs!!

            val baseIso = (telemetry.iso ?: DEFAULT_NIGHT_BASE_ISO).coerceIn(isoRange.first, isoRange.last)
            val maxHandheld = minOf(expRange.last, MAX_HANDHELD_EXPOSURE_NS).coerceAtLeast(expRange.first)
            val refExp = (telemetry.exposureTimeNs ?: DEFAULT_NIGHT_BASE_EXP_NS)
                .coerceIn(expRange.first, maxHandheld)

            // 1. Highlight-protection frame (-2 EV exposure)
            val underExp = (refExp / 4L).coerceIn(expRange.first, maxHandheld)
            val underIso = (baseIso * 0.75f).roundToInt().coerceIn(isoRange.first, isoRange.last)
            frames += ExposureFramePlan(
                index = 0,
                role = NightBracketRole.UNDEREXPOSED_HIGHLIGHTS,
                exposureTimeNs = underExp,
                iso = underIso,
                useManualAe = true,
            )

            // 2. Reference base frames for sharp alignment anchor & midtone noise reduction
            repeat(refCount) { offset ->
                frames += ExposureFramePlan(
                    index = frames.size,
                    role = NightBracketRole.REFERENCE_BASE,
                    exposureTimeNs = refExp,
                    iso = baseIso,
                    useManualAe = true,
                )
            }

            // 3. Long shadow-lifting frames (2.5x shutter up to handheld ceiling + modest ISO lift)
            val desiredLongExp = (refExp * 5L) / 2L
            val longExp = desiredLongExp.coerceIn(refExp, maxHandheld)
            val longIso = if (desiredLongExp > maxHandheld) {
                (baseIso * 1.35f).roundToInt().coerceIn(isoRange.first, isoRange.last)
            } else {
                baseIso
            }
            repeat(longCount) {
                frames += ExposureFramePlan(
                    index = frames.size,
                    role = NightBracketRole.LONG_SHADOWS,
                    exposureTimeNs = longExp,
                    iso = longIso,
                    useManualAe = true,
                )
            }

            val totalMs = frames.sumOf { ((it.exposureTimeNs ?: 0L) / 1_000_000L) + FRAME_READOUT_OVERHEAD_MS }
            return MultiFrameCapturePlan(
                mode = CaptureSessionMode.NIGHT,
                frames = frames,
                estimatedTotalDurationMs = totalMs,
            )
        }

        // AE-compensation bracketing fallback when MANUAL_SENSOR is unavailable.
        val underEv = evToSteps(-2.0f, capabilities)
        val longEv = evToSteps(1.5f, capabilities)
        frames += ExposureFramePlan(
            index = 0,
            role = NightBracketRole.UNDEREXPOSED_HIGHLIGHTS,
            exposureTimeNs = null,
            iso = null,
            evCompensationSteps = underEv,
            useManualAe = false,
        )
        repeat(refCount) {
            frames += ExposureFramePlan(
                index = frames.size,
                role = NightBracketRole.REFERENCE_BASE,
                exposureTimeNs = null,
                iso = null,
                evCompensationSteps = 0,
                useManualAe = false,
            )
        }
        repeat(longCount) {
            frames += ExposureFramePlan(
                index = frames.size,
                role = NightBracketRole.LONG_SHADOWS,
                exposureTimeNs = null,
                iso = null,
                evCompensationSteps = longEv,
                useManualAe = false,
            )
        }

        return MultiFrameCapturePlan(
            mode = CaptureSessionMode.NIGHT,
            frames = frames,
            estimatedTotalDurationMs = count * FALLBACK_AE_FRAME_MS,
        )
    }

    fun buildAstroPlan(
        capabilities: ProCapabilities,
        frameCount: Int = DEFAULT_ASTRO_FRAMES,
        targetFrameExposureNs: Long = DEFAULT_ASTRO_FRAME_EXPOSURE_NS,
        targetIso: Int = DEFAULT_ASTRO_ISO,
    ): MultiFrameCapturePlan {
        val count = frameCount.coerceIn(MIN_ASTRO_FRAMES, MAX_ASTRO_FRAMES)
        val frames = ArrayList<ExposureFramePlan>(count)

        if (capabilities.supportsManualExposure) {
            val isoRange = capabilities.isoRange!!
            val expRange = capabilities.exposureTimeRangeNs!!
            val maxAstroExp = minOf(expRange.last, MAX_ASTRO_FRAME_EXPOSURE_NS).coerceAtLeast(expRange.first)
            val clampedExp = targetFrameExposureNs.coerceIn(expRange.first, maxAstroExp)
            val clampedIso = targetIso.coerceIn(isoRange.first, isoRange.last)

            repeat(count) { idx ->
                frames += ExposureFramePlan(
                    index = idx,
                    role = NightBracketRole.ASTRO_LONG,
                    exposureTimeNs = clampedExp,
                    iso = clampedIso,
                    useManualAe = true,
                )
            }
            val totalMs = count * ((clampedExp / 1_000_000L) + FRAME_READOUT_OVERHEAD_MS)
            return MultiFrameCapturePlan(
                mode = CaptureSessionMode.ASTRO,
                frames = frames,
                estimatedTotalDurationMs = totalMs,
            )
        }

        val maxEv = if (capabilities.supportsExposureCompensation) {
            capabilities.aeCompensationRange.last
        } else {
            0
        }
        repeat(count) { idx ->
            frames += ExposureFramePlan(
                index = idx,
                role = NightBracketRole.ASTRO_LONG,
                exposureTimeNs = null,
                iso = null,
                evCompensationSteps = maxEv,
                useManualAe = false,
            )
        }
        return MultiFrameCapturePlan(
            mode = CaptureSessionMode.ASTRO,
            frames = frames,
            estimatedTotalDurationMs = count * 500L,
        )
    }

    /**
     * Picks an optimal `YUV_420_888` burst capture resolution matching [targetAspectRatio] while
     * staying within a safe ~12.5MP memory budget for multi-frame stacking.
     */
    fun chooseOptimalYuvBurstSize(
        available: List<CameraSize>,
        targetAspectRatio: Float,
    ): CameraSize? {
        if (available.isEmpty()) return null
        val bounded = available.filter {
            it.width <= MAX_BURST_YUV_WIDTH && it.height <= MAX_BURST_YUV_HEIGHT
        }
        val pool = bounded.ifEmpty { listOf(available.minBy { it.area }) }
        return SizeSelector.chooseOptimalJpegSize(
            available = pool,
            targetAspectRatio = targetAspectRatio,
        )
    }

    private fun evToSteps(ev: Float, capabilities: ProCapabilities): Int {
        if (!capabilities.supportsExposureCompensation || capabilities.aeCompensationStepEv <= 0f) {
            return 0
        }
        val raw = (ev / capabilities.aeCompensationStepEv).roundToInt()
        return raw.coerceIn(
            capabilities.aeCompensationRange.first,
            capabilities.aeCompensationRange.last,
        )
    }
}
