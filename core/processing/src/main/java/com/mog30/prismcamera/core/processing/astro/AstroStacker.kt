package com.mog30.prismcamera.core.processing.astro

import com.mog30.prismcamera.core.camera.capture.CapturedYuvFrame
import com.mog30.prismcamera.core.processing.night.FrameAlignment
import com.mog30.prismcamera.core.processing.night.MergedHdrYuv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs

enum class AstroStackMode(val label: String) {
    STAR_STACK("Star Stack"),
    LIGHT_TRAILS("Light Trails"),
}

/**
 * Pure computational astrophotography stacker supporting:
 * - [AstroStackMode.STAR_STACK]: aligned sigma-clipped mean stacking rejecting single-frame
 *   satellite/airplane streaks and hot pixels while boosting faint starlight SNR by `~sqrt(N)`.
 * - [AstroStackMode.LIGHT_TRAILS]: maximum-luminance light accumulation preserving colorful star
 *   arcs and light painting trails over a denoised dark background.
 */
object AstroStacker {

    private const val INV_255 = 1f / 255f
    private const val MAX_WORKERS = 6
    private const val TRAIL_ACTIVATION_THRESHOLD = 0.08f
    private const val SIGMA_CLIP_FACTOR = 1.8f

    suspend fun stackFrames(
        frames: List<CapturedYuvFrame>,
        alignments: List<FrameAlignment>,
        mode: AstroStackMode,
    ): MergedHdrYuv {
        require(frames.isNotEmpty()) { "Cannot stack an empty astro burst" }
        require(frames.size == alignments.size) { "Astro frames and alignments count mismatch" }

        val ref = frames[0]
        val w = ref.width
        val h = ref.height
        val cw = ref.chromaWidth
        val ch = ref.chromaHeight

        val hdrY = FloatArray(w * h)
        val mergedU = FloatArray(cw * ch)
        val mergedV = FloatArray(cw * ch)

        val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, MAX_WORKERS)
        val yRowsPerChunk = ((h + workerCount - 1) / workerCount).coerceAtLeast(1)
        val cRowsPerChunk = ((ch + workerCount - 1) / workerCount).coerceAtLeast(1)

        coroutineScope {
            when (mode) {
                AstroStackMode.STAR_STACK -> {
                    val yJobs = (0 until h step yRowsPerChunk).map { startRow ->
                        val endRow = (startRow + yRowsPerChunk).coerceAtMost(h)
                        async(Dispatchers.Default) {
                            val samples = FloatArray(frames.size)
                            for (y in startRow until endRow) {
                                val rowOff = y * w
                                for (x in 0 until w) {
                                    var count = 0
                                    for (k in frames.indices) {
                                        val align = alignments[k]
                                        val ax = x + align.dx
                                        val ay = y + align.dy
                                        if (ax in 0 until w && ay in 0 until h) {
                                            samples[count++] =
                                                (frames[k].yPlane[ay * w + ax].toInt() and 0xFF) * INV_255
                                        }
                                    }
                                    hdrY[rowOff + x] = computeSigmaClippedMean(samples, count)
                                }
                            }
                        }
                    }

                    val cJobs = (0 until ch step cRowsPerChunk).map { startRow ->
                        val endRow = (startRow + cRowsPerChunk).coerceAtMost(ch)
                        async(Dispatchers.Default) {
                            for (cy in startRow until endRow) {
                                val rowOff = cy * cw
                                for (cx in 0 until cw) {
                                    var sumU = 0f
                                    var sumV = 0f
                                    var count = 0
                                    for (k in frames.indices) {
                                        val align = alignments[k]
                                        val acx = cx + (align.dx / 2)
                                        val acy = cy + (align.dy / 2)
                                        if (acx in 0 until cw && acy in 0 until ch) {
                                            val idx = acy * cw + acx
                                            sumU += (frames[k].uPlane[idx].toInt() and 0xFF) * INV_255 - 0.5f
                                            sumV += (frames[k].vPlane[idx].toInt() and 0xFF) * INV_255 - 0.5f
                                            count++
                                        }
                                    }
                                    if (count > 0) {
                                        mergedU[rowOff + cx] = sumU / count
                                        mergedV[rowOff + cx] = sumV / count
                                    }
                                }
                            }
                        }
                    }

                    yJobs.awaitAll()
                    cJobs.awaitAll()
                }

                AstroStackMode.LIGHT_TRAILS -> {
                    val winningFrameIdx = IntArray(w * h)
                    val yJobs = (0 until h step yRowsPerChunk).map { startRow ->
                        val endRow = (startRow + yRowsPerChunk).coerceAtMost(h)
                        async(Dispatchers.Default) {
                            val invN = 1f / frames.size.toFloat()
                            for (y in startRow until endRow) {
                                val rowOff = y * w
                                for (x in 0 until w) {
                                    val idx = rowOff + x
                                    var maxY = 0f
                                    var sumY = 0f
                                    var winner = 0
                                    for (k in frames.indices) {
                                        val yVal = (frames[k].yPlane[idx].toInt() and 0xFF) * INV_255
                                        sumY += yVal
                                        if (yVal > maxY) {
                                            maxY = yVal
                                            winner = k
                                        }
                                    }
                                    val avgY = sumY * invN
                                    // Smoothly transition from denoised background average to crisp
                                    // maximum-luminance trail whenever a light source passes through.
                                    val excess = (maxY - avgY).coerceAtLeast(0f)
                                    val trailWeight = (excess / TRAIL_ACTIVATION_THRESHOLD).coerceIn(0f, 1f)
                                    hdrY[idx] = avgY * (1f - trailWeight) + maxY * trailWeight
                                    winningFrameIdx[idx] = if (trailWeight > 0.35f) winner else -1
                                }
                            }
                        }
                    }
                    yJobs.awaitAll()

                    val cJobs = (0 until ch step cRowsPerChunk).map { startRow ->
                        val endRow = (startRow + cRowsPerChunk).coerceAtMost(ch)
                        async(Dispatchers.Default) {
                            val invN = 1f / frames.size.toFloat()
                            for (cy in startRow until endRow) {
                                val cRowOff = cy * cw
                                val ySampleRow = (cy * 2).coerceAtMost(h - 1) * w
                                for (cx in 0 until cw) {
                                    val cIdx = cRowOff + cx
                                    val winner = winningFrameIdx[ySampleRow + (cx * 2).coerceAtMost(w - 1)]
                                    if (winner >= 0) {
                                        mergedU[cIdx] = (frames[winner].uPlane[cIdx].toInt() and 0xFF) * INV_255 - 0.5f
                                        mergedV[cIdx] = (frames[winner].vPlane[cIdx].toInt() and 0xFF) * INV_255 - 0.5f
                                    } else {
                                        var sumU = 0f
                                        var sumV = 0f
                                        for (k in frames.indices) {
                                            sumU += (frames[k].uPlane[cIdx].toInt() and 0xFF) * INV_255 - 0.5f
                                            sumV += (frames[k].vPlane[cIdx].toInt() and 0xFF) * INV_255 - 0.5f
                                        }
                                        mergedU[cIdx] = sumU * invN
                                        mergedV[cIdx] = sumV * invN
                                    }
                                }
                            }
                        }
                    }
                    cJobs.awaitAll()
                }
            }
        }

        return MergedHdrYuv(
            width = w,
            height = h,
            chromaWidth = cw,
            chromaHeight = ch,
            hdrY = hdrY,
            mergedU = mergedU,
            mergedV = mergedV,
        )
    }

    /**
     * Computes a sigma-clipped mean over `samples[0 until count]`. When at least 4 frames exist,
     * single-frame positive/negative outliers (airplanes, satellites, hot pixels) exceeding
     * `median + SIGMA_CLIP_FACTOR * MAD` are rejected before averaging.
     */
    internal fun computeSigmaClippedMean(samples: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        if (count < 4) {
            var sum = 0f
            for (i in 0 until count) sum += samples[i]
            return sum / count.toFloat()
        }

        // Insertion sort (tiny N <= 16 -> zero allocations, faster than TimSort).
        for (i in 1 until count) {
            val key = samples[i]
            var j = i - 1
            while (j >= 0 && samples[j] > key) {
                samples[j + 1] = samples[j]
                j--
            }
            samples[j + 1] = key
        }

        val median = if (count % 2 == 1) {
            samples[count / 2]
        } else {
            0.5f * (samples[count / 2 - 1] + samples[count / 2])
        }

        var devSum = 0f
        for (i in 0 until count) {
            devSum += abs(samples[i] - median)
        }
        val mad = (devSum / count.toFloat()).coerceAtLeast(0.015f)
        val threshold = mad * SIGMA_CLIP_FACTOR

        var keptSum = 0f
        var keptCount = 0
        for (i in 0 until count) {
            if (abs(samples[i] - median) <= threshold) {
                keptSum += samples[i]
                keptCount++
            }
        }
        return if (keptCount > 0) keptSum / keptCount.toFloat() else median
    }
}
