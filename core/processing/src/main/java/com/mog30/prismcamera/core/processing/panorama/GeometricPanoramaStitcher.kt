package com.mog30.prismcamera.core.processing.panorama

import com.mog30.prismcamera.core.camera.capture.CapturedPanoramaSequence
import com.mog30.prismcamera.core.camera.capture.CapturedYuvFrame
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureMode
import com.mog30.prismcamera.core.camera.capture.PanoramaKeyFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Pure-Kotlin geometric [PanoramaStitcher] implementing inverse cylindrical / 360° wrap-around
 * projection with upright orientation mapping, vertical horizon alignment, and raised-cosine
 * feather seam blending across parallel horizontal strips on [Dispatchers.Default].
 */
class GeometricPanoramaStitcher : PanoramaStitcher {

    override val backendKind: StitchBackendKind = StitchBackendKind.GEOMETRIC_CPU
    override val isAvailable: Boolean = true

    override suspend fun stitch(
        sequence: CapturedPanoramaSequence,
        onProgress: (stageLabel: String, fraction: Float) -> Unit,
    ): Result<PanoramaStitchResult> = runCatching {
        require(sequence.frames.isNotEmpty()) { "Cannot stitch an empty panorama sequence" }

        withContext(Dispatchers.Default) {
            onProgress("Computing projection", 0.08f)

            val frames = sequence.frames
            val rotDeg = ((sequence.jpegOrientationDegrees % 360) + 360) % 360
            val swapAxes = rotDeg == 90 || rotDeg == 270
            val sampleFrame = frames.first().yuvFrame
            val uprightFrameW = if (swapAxes) sampleFrame.height else sampleFrame.width
            val uprightFrameH = if (swapAxes) sampleFrame.width else sampleFrame.height

            val hFovDeg = sequence.horizontalFovDegrees.coerceIn(25f, 120f)
            val vFovDeg = sequence.verticalFovDegrees.coerceIn(20f, 110f)
            val halfHFovDeg = hFovDeg * 0.5f
            val halfVFovDeg = vFovDeg * 0.5f
            val tanHalfHFov = tan((halfHFovDeg * DEG_TO_RAD).toDouble()).toFloat()
            val tanHalfVFov = tan((halfVFovDeg * DEG_TO_RAD).toDouble()).toFloat()

            val is360 = sequence.mode == PanoramaCaptureMode.SPHERICAL_360
            val projection = if (is360) {
                PanoramaProjection.EQUIRECTANGULAR_360
            } else {
                PanoramaProjection.CYLINDRICAL
            }

            val minFrameYaw = frames.minOf { it.yawDegrees }
            val maxFrameYaw = frames.maxOf { it.yawDegrees }
            val measuredCoverage = (maxFrameYaw - minFrameYaw + hFovDeg).coerceIn(hFovDeg, 360f)

            val minCanvasYawDeg: Float
            val canvasYawSpanDeg: Float
            if (is360) {
                minCanvasYawDeg = 0f
                canvasYawSpanDeg = 360f
            } else {
                minCanvasYawDeg = minFrameYaw - halfHFovDeg
                canvasYawSpanDeg = (maxFrameYaw - minFrameYaw + hFovDeg).coerceIn(hFovDeg, 360f)
            }

            // Preserve natural angular resolution up to a memory-safe 4K+ horizontal budget.
            val nativePxPerDeg = uprightFrameW.toFloat() / hFovDeg
            val maxPxPerDegByWidth = MAX_OUTPUT_WIDTH.toFloat() / canvasYawSpanDeg
            val maxPxPerDegByHeight = MAX_OUTPUT_HEIGHT.toFloat() / vFovDeg
            val pxPerDeg = minOf(nativePxPerDeg, maxPxPerDegByWidth, maxPxPerDegByHeight)
                .coerceAtLeast(MIN_PX_PER_DEG)

            val outW = (canvasYawSpanDeg * pxPerDeg).roundToInt().coerceIn(64, MAX_OUTPUT_WIDTH)
            val outH = (vFovDeg * pxPerDeg).roundToInt().coerceIn(48, MAX_OUTPUT_HEIGHT)

            // Center vertical band around median pitch across frames so horizon stays level.
            val sortedPitches = frames.map { it.pitchDegrees }.sorted()
            val medianPitchDeg = sortedPitches[sortedPitches.size / 2]

            onProgress("Refining horizon seams", 0.20f)
            val refinedPitchOffsets = refineVerticalSeamOffsets(
                frames = frames,
                rotDeg = rotDeg,
                hFovDeg = hFovDeg,
                vFovDeg = vFovDeg,
            )

            onProgress("Projecting & blending", 0.30f)
            val outPixels = IntArray(outW * outH)
            val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, MAX_WORKERS)
            val rowsPerChunk = ((outH + workerCount - 1) / workerCount).coerceAtLeast(1)

            val halfCanvasVerticalDeg = vFovDeg * 0.5f

            coroutineScope {
                val jobs = (0 until outH step rowsPerChunk).map { startRow ->
                    val endRow = (startRow + rowsPerChunk).coerceAtMost(outH)
                    async(Dispatchers.Default) {
                        val rgbScratch = FloatArray(3)
                        for (oy in startRow until endRow) {
                            val vFrac = (oy + 0.5f) / outH.toFloat()
                            val worldPitchDeg = medianPitchDeg + (vFrac - 0.5f) * (halfCanvasVerticalDeg * 2f)
                            val rowOff = oy * outW

                            for (ox in 0 until outW) {
                                val uFrac = (ox + 0.5f) / outW.toFloat()
                                val worldYawDeg = minCanvasYawDeg + uFrac * canvasYawSpanDeg

                                var sumR = 0f
                                var sumG = 0f
                                var sumB = 0f
                                var weightSum = 0f

                                for (k in frames.indices) {
                                    val kf = frames[k]
                                    val dYawDeg = if (is360) {
                                        wrapAngleDiffDegrees(worldYawDeg, kf.yawDegrees)
                                    } else {
                                        worldYawDeg - kf.yawDegrees
                                    }
                                    if (abs(dYawDeg) > halfHFovDeg) continue

                                    val framePitchDeg = kf.pitchDegrees + refinedPitchOffsets[k]
                                    val dPitchDeg = worldPitchDeg - framePitchDeg
                                    if (abs(dPitchDeg) > halfVFovDeg * 1.15f) continue

                                    val dYawRad = dYawDeg * DEG_TO_RAD
                                    val dPitchRad = dPitchDeg * DEG_TO_RAD
                                    val cosYaw = cos(dYawRad.toDouble()).toFloat().coerceAtLeast(0.2f)

                                    val uRect = 0.5f + tan(dYawRad.toDouble()).toFloat() / (2f * tanHalfHFov)
                                    val vRect = 0.5f + tan(dPitchRad.toDouble()).toFloat() / (2f * tanHalfVFov * cosYaw)

                                    if (uRect <= EDGE_MARGIN || uRect >= 1f - EDGE_MARGIN ||
                                        vRect <= EDGE_MARGIN || vRect >= 1f - EDGE_MARGIN
                                    ) {
                                        continue
                                    }

                                    // Smooth C1 raised-cosine feather weight peaking at frame center.
                                    val sinU = sin(PI * uRect.toDouble()).toFloat()
                                    val sinV = sin(PI * vRect.toDouble()).toFloat()
                                    val weight = (sinU * sinU * sinV * sinV).coerceAtLeast(1e-4f)

                                    sampleUprightRgbBilinear(
                                        frame = kf.yuvFrame,
                                        uprightU = uRect,
                                        uprightV = vRect,
                                        rotationDegrees = rotDeg,
                                        outRgb = rgbScratch,
                                    )
                                    sumR += rgbScratch[0] * weight
                                    sumG += rgbScratch[1] * weight
                                    sumB += rgbScratch[2] * weight
                                    weightSum += weight
                                }

                                if (weightSum > 0f) {
                                    val invW = 1f / weightSum
                                    val ir = (sumR * invW * 255f).roundToInt().coerceIn(0, 255)
                                    val ig = (sumG * invW * 255f).roundToInt().coerceIn(0, 255)
                                    val ib = (sumB * invW * 255f).roundToInt().coerceIn(0, 255)
                                    outPixels[rowOff + ox] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
                                } else {
                                    outPixels[rowOff + ox] = 0xFF000000.toInt()
                                }
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }

            onProgress("Finalizing panorama", 0.90f)
            PanoramaStitchResult(
                width = outW,
                height = outH,
                argbPixels = outPixels,
                projection = projection,
                backendUsed = StitchBackendKind.GEOMETRIC_CPU,
                horizontalCoverageDegrees = if (is360) 360f else measuredCoverage,
            )
        }
    }

    /**
     * Lightweight 1D vertical luminance correlation between consecutive keyframes to absorb residual
     * pitch drift (`±3.5°`) so horizon lines align cleanly across seams.
     */
    private fun refineVerticalSeamOffsets(
        frames: List<PanoramaKeyFrame>,
        rotDeg: Int,
        hFovDeg: Float,
        vFovDeg: Float,
    ): FloatArray {
        val offsets = FloatArray(frames.size)
        if (frames.size < 2) return offsets

        val stepDeg = 0.35f
        val maxSteps = 8 // ±2.8 degrees fine pitch refinement

        for (i in 1 until frames.size) {
            val prev = frames[i - 1]
            val curr = frames[i]
            val yawStep = curr.yawDegrees - prev.yawDegrees
            if (abs(yawStep) < 2f || abs(yawStep) > hFovDeg * 0.85f) {
                offsets[i] = offsets[i - 1]
                continue
            }

            val overlapCenterYaw = 0.5f * (prev.yawDegrees + curr.yawDegrees)
            val prevU = (0.5f + (overlapCenterYaw - prev.yawDegrees) / hFovDeg).coerceIn(0.15f, 0.85f)
            val currU = (0.5f + (overlapCenterYaw - curr.yawDegrees) / hFovDeg).coerceIn(0.15f, 0.85f)
            val basePitchDiff = (curr.pitchDegrees - prev.pitchDegrees) - offsets[i - 1]

            var bestShiftDeg = 0f
            var bestSad = Float.POSITIVE_INFINITY

            for (s in -maxSteps..maxSteps) {
                val candShiftDeg = s * stepDeg
                var sad = 0f
                var samples = 0
                for (rowIdx in 4..20) {
                    val vPrev = rowIdx / 24f
                    val vCurr = vPrev - ((basePitchDiff + candShiftDeg) / vFovDeg)
                    if (vCurr in 0.08f..0.92f) {
                        val yPrev = sampleUprightLuma(prev.yuvFrame, prevU, vPrev, rotDeg)
                        val yCurr = sampleUprightLuma(curr.yuvFrame, currU, vCurr, rotDeg)
                        sad += abs(yPrev - yCurr)
                        samples++
                    }
                }
                if (samples >= 6) {
                    val mae = sad / samples.toFloat()
                    if (mae < bestSad) {
                        bestSad = mae
                        bestShiftDeg = candShiftDeg
                    }
                }
            }
            offsets[i] = (offsets[i - 1] + bestShiftDeg).coerceIn(-4f, 4f)
        }
        return offsets
    }

    private fun sampleUprightLuma(
        frame: CapturedYuvFrame,
        uprightU: Float,
        uprightV: Float,
        rotationDegrees: Int,
    ): Float {
        val (rawU, rawV) = uprightToRawUv(uprightU, uprightV, rotationDegrees)
        val rx = (rawU * (frame.width - 1)).roundToInt().coerceIn(0, frame.width - 1)
        val ry = (rawV * (frame.height - 1)).roundToInt().coerceIn(0, frame.height - 1)
        return (frame.yPlane[ry * frame.width + rx].toInt() and 0xFF) * INV_255
    }

    private fun sampleUprightRgbBilinear(
        frame: CapturedYuvFrame,
        uprightU: Float,
        uprightV: Float,
        rotationDegrees: Int,
        outRgb: FloatArray,
    ) {
        val (rawU, rawV) = uprightToRawUv(uprightU, uprightV, rotationDegrees)
        val w = frame.width
        val h = frame.height
        val cw = frame.chromaWidth
        val ch = frame.chromaHeight

        val fx = (rawU * (w - 1)).coerceIn(0f, (w - 1).toFloat())
        val fy = (rawV * (h - 1)).coerceIn(0f, (h - 1).toFloat())
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val tx = fx - x0
        val ty = fy - y0

        val y00 = (frame.yPlane[y0 * w + x0].toInt() and 0xFF) * INV_255
        val y10 = (frame.yPlane[y0 * w + x1].toInt() and 0xFF) * INV_255
        val y01 = (frame.yPlane[y1 * w + x0].toInt() and 0xFF) * INV_255
        val y11 = (frame.yPlane[y1 * w + x1].toInt() and 0xFF) * INV_255
        val yTop = y00 + (y10 - y00) * tx
        val yBot = y01 + (y11 - y01) * tx
        val yVal = yTop + (yBot - yTop) * ty

        val cx = (x0 ushr 1).coerceIn(0, cw - 1)
        val cy = (y0 ushr 1).coerceIn(0, ch - 1)
        val cIdx = cy * cw + cx
        val uVal = (frame.uPlane[cIdx].toInt() and 0xFF) * INV_255 - 0.5f
        val vVal = (frame.vPlane[cIdx].toInt() and 0xFF) * INV_255 - 0.5f

        outRgb[0] = (yVal + 1.402f * vVal).coerceIn(0f, 1f)
        outRgb[1] = (yVal - 0.344136f * uVal - 0.714136f * vVal).coerceIn(0f, 1f)
        outRgb[2] = (yVal + 1.772f * uVal).coerceIn(0f, 1f)
    }

    private fun uprightToRawUv(
        u: Float,
        v: Float,
        rotationDegrees: Int,
    ): Pair<Float, Float> = when (rotationDegrees) {
        90 -> v to (1f - u)
        180 -> (1f - u) to (1f - v)
        270 -> (1f - v) to u
        else -> u to v
    }

    companion object {
        private const val DEG_TO_RAD = (PI / 180.0).toFloat()
        private const val INV_255 = 1f / 255f
        private const val EDGE_MARGIN = 0.005f
        private const val MAX_OUTPUT_WIDTH = 4096
        private const val MAX_OUTPUT_HEIGHT = 2048
        private const val MIN_PX_PER_DEG = 2.0f
        private const val MAX_WORKERS = 6

        /**
         * Shortest signed angular difference `target - anchor` wrapped into `[-180°, +180°]`.
         */
        fun wrapAngleDiffDegrees(targetDeg: Float, anchorDeg: Float): Float {
            var diff = (targetDeg - anchorDeg) % 360f
            if (diff > 180f) diff -= 360f
            if (diff < -180f) diff += 360f
            return diff
        }
    }
}
