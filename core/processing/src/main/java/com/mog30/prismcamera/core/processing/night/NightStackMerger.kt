package com.mog30.prismcamera.core.processing.night

import com.mog30.prismcamera.core.camera.capture.CapturedYuvFrame
import com.mog30.prismcamera.core.camera.capture.NightBracketRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs

/**
 * Floating-point HDR merged YUV buffer produced by [NightStackMerger]:
 * - [hdrY]: full-resolution linear-exposure radiance luminance (`>= 0f`, may exceed `1f` in recovered highlights)
 * - [mergedU], [mergedV]: denoised chroma planes at `(width + 1) / 2` × `(height + 1) / 2` in `[-0.5f..0.5f]`
 */
class MergedHdrYuv(
    val width: Int,
    val height: Int,
    val chromaWidth: Int,
    val chromaHeight: Int,
    val hdrY: FloatArray,
    val mergedU: FloatArray,
    val mergedV: FloatArray,
)

/**
 * Ghost-resistant HDR+ multi-frame YUV merger.
 *
 * Aligns and combines bracketed highlight, reference, and long-shadow frames using noise-adaptive
 * temporal robustness weights (rejecting moving subjects to prevent ghosting), recovering clipped
 * highlights from underexposed frames while reducing both luminance and chroma noise.
 */
object NightStackMerger {

    private const val INV_255 = 1f / 255f
    private const val MAX_WORKERS = 6

    fun selectReferenceIndex(frames: List<CapturedYuvFrame>): Int {
        if (frames.isEmpty()) return 0
        val baseIndex = frames.indexOfFirst { it.role == NightBracketRole.REFERENCE_BASE }
        return if (baseIndex >= 0) baseIndex else 0
    }

    suspend fun mergeAlignedFrames(
        referenceIndex: Int,
        frames: List<CapturedYuvFrame>,
        alignments: List<FrameAlignment>,
    ): MergedHdrYuv {
        require(frames.isNotEmpty()) { "Cannot merge an empty frame list" }
        require(frames.size == alignments.size) { "Frames and alignments count mismatch" }

        val refIdx = referenceIndex.coerceIn(0, frames.lastIndex)
        val ref = frames[refIdx]
        val w = ref.width
        val h = ref.height
        val cw = ref.chromaWidth
        val ch = ref.chromaHeight

        val relExposures = FloatArray(frames.size) { idx ->
            if (idx == refIdx) 1f else computeRelativeExposure(ref, frames[idx])
        }
        val hasUnderexposed = frames.anyIndexed { idx, frame ->
            idx != refIdx &&
                (frame.role == NightBracketRole.UNDEREXPOSED_HIGHLIGHTS || relExposures[idx] < 0.6f)
        }

        val hdrY = FloatArray(w * h)
        val mergedU = FloatArray(cw * ch)
        val mergedV = FloatArray(cw * ch)

        val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, MAX_WORKERS)
        val yRowsPerChunk = ((h + workerCount - 1) / workerCount).coerceAtLeast(1)
        val cRowsPerChunk = ((ch + workerCount - 1) / workerCount).coerceAtLeast(1)

        coroutineScope {
            // 1. Merge full-resolution luminance plane with ghost rejection & HDR highlight recovery.
            val yJobs = (0 until h step yRowsPerChunk).map { startRow ->
                val endRow = (startRow + yRowsPerChunk).coerceAtMost(h)
                async(Dispatchers.Default) {
                    val refYData = ref.yPlane
                    for (y in startRow until endRow) {
                        val rowOff = y * w
                        for (x in 0 until w) {
                            val idx = rowOff + x
                            val refY = (refYData[idx].toInt() and 0xFF) * INV_255
                            val refClipped = refY >= 0.96f && hasUnderexposed

                            var weightSum = if (refClipped) 0.20f else 1.0f
                            var accY = refY * weightSum

                            for (k in frames.indices) {
                                if (k == refIdx) continue
                                val alt = frames[k]
                                val align = alignments[k]
                                val ax = x + align.dx
                                val ay = y + align.dy
                                if (ax !in 0 until w || ay !in 0 until h) continue

                                val altY = (alt.yPlane[ay * w + ax].toInt() and 0xFF) * INV_255
                                val relEv = relExposures[k]
                                val isUnder = alt.role == NightBracketRole.UNDEREXPOSED_HIGHLIGHTS || relEv < 0.6f
                                val isLong = alt.role == NightBracketRole.LONG_SHADOWS || relEv > 1.35f

                                // Skip blown pixels in long-exposure frames.
                                if (isLong && altY >= 0.95f) continue
                                // Only use noisy underexposed frame where reference is approaching highlight clip.
                                if (isUnder && refY < 0.72f) continue

                                val radY = altY / relEv
                                val wGhost = if (refClipped && isUnder) {
                                    // Reference is saturated -> trust underexposed frame to rescue highlight detail.
                                    1.0f
                                } else {
                                    val diff = abs(radY - refY)
                                    val sigma = 0.055f + 0.075f * refY
                                    val ratio = diff / sigma
                                    1f / (1f + ratio * ratio)
                                }

                                val snrWeight = when {
                                    isUnder && refClipped -> 2.4f
                                    isUnder -> 0.8f
                                    isLong -> relEv.coerceIn(1.0f, 2.5f)
                                    else -> 1.0f
                                }
                                val wTotal = wGhost * snrWeight
                                accY += radY * wTotal
                                weightSum += wTotal
                            }

                            hdrY[idx] = if (weightSum > 1e-5f) accY / weightSum else refY
                        }
                    }
                }
            }

            // 2. Merge half-resolution chroma planes (U, V) to crush low-light color blotches.
            val cJobs = (0 until ch step cRowsPerChunk).map { startRow ->
                val endRow = (startRow + cRowsPerChunk).coerceAtMost(ch)
                async(Dispatchers.Default) {
                    val refUData = ref.uPlane
                    val refVData = ref.vPlane
                    for (cy in startRow until endRow) {
                        val rowOff = cy * cw
                        for (cx in 0 until cw) {
                            val idx = rowOff + cx
                            val refU = (refUData[idx].toInt() and 0xFF) * INV_255 - 0.5f
                            val refV = (refVData[idx].toInt() and 0xFF) * INV_255 - 0.5f

                            var wSum = 1.0f
                            var accU = refU
                            var accV = refV

                            for (k in frames.indices) {
                                if (k == refIdx) continue
                                val alt = frames[k]
                                val relEv = relExposures[k]
                                // Skip heavily underexposed chroma in shadow areas.
                                if (relEv < 0.6f) continue

                                val align = alignments[k]
                                val acx = cx + (align.dx / 2)
                                val acy = cy + (align.dy / 2)
                                if (acx !in 0 until cw || acy !in 0 until ch) continue

                                val aIdx = acy * cw + acx
                                val altU = (alt.uPlane[aIdx].toInt() and 0xFF) * INV_255 - 0.5f
                                val altV = (alt.vPlane[aIdx].toInt() and 0xFF) * INV_255 - 0.5f

                                val diff = abs(altU - refU) + abs(altV - refV)
                                val ratio = diff / 0.08f
                                val wGhost = 1f / (1f + ratio * ratio)
                                val wTotal = wGhost * relEv.coerceIn(0.8f, 2.0f)

                                accU += altU * wTotal
                                accV += altV * wTotal
                                wSum += wTotal
                            }

                            mergedU[idx] = accU / wSum
                            mergedV[idx] = accV / wSum
                        }
                    }
                }
            }

            yJobs.awaitAll()
            cJobs.awaitAll()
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

    private fun computeRelativeExposure(
        ref: CapturedYuvFrame,
        alt: CapturedYuvFrame,
    ): Float {
        if (ref.exposureTimeNs > 0L && alt.exposureTimeNs > 0L && ref.iso > 0 && alt.iso > 0) {
            val refProduct = ref.exposureTimeNs.toDouble() * ref.iso.toDouble()
            val altProduct = alt.exposureTimeNs.toDouble() * alt.iso.toDouble()
            if (refProduct > 0.0 && altProduct > 0.0) {
                return (altProduct / refProduct).toFloat().coerceIn(0.15f, 6.0f)
            }
        }
        return when (alt.role) {
            NightBracketRole.UNDEREXPOSED_HIGHLIGHTS -> 0.25f
            NightBracketRole.LONG_SHADOWS -> 2.2f
            NightBracketRole.REFERENCE_BASE, NightBracketRole.ASTRO_LONG -> 1.0f
        }
    }

    private inline fun <T> List<T>.anyIndexed(predicate: (Int, T) -> Boolean): Boolean {
        for (i in indices) {
            if (predicate(i, this[i])) return true
        }
        return false
    }
}
