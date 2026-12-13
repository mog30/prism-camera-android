package com.mog30.prismcamera.core.processing.night

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.roundToInt

/**
 * Filmic global + local HDR tone mapper converting a merged floating-point [MergedHdrYuv] radiance
 * buffer into display-ready `ARGB_8888` pixels with lifted night shadows, smooth highlight rolloff,
 * and preserved chroma fidelity.
 */
object HdrToneMapper {

    private const val MAX_WORKERS = 6
    private const val BASE_DOWNSAMPLE = 8

    suspend fun toneMapToArgb(
        merged: MergedHdrYuv,
        shadowLift: Float = 0.14f,
        localContrast: Float = 0.20f,
        whitePoint: Float = 2.6f,
        chromaSaturation: Float = 1.06f,
    ): IntArray {
        val w = merged.width
        val h = merged.height
        val cw = merged.chromaWidth
        val ch = merged.chromaHeight
        val outPixels = IntArray(w * h)

        val baseMap = buildBlurredLuminanceBase(merged.hdrY, w, h)
        val invWhiteSq = 1f / (whitePoint.coerceAtLeast(1.1f) * whitePoint.coerceAtLeast(1.1f))
        val safeShadowLift = shadowLift.coerceIn(0f, 0.35f)
        val safeLocalContrast = localContrast.coerceIn(0f, 0.45f)

        val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, MAX_WORKERS)
        val rowsPerChunk = ((h + workerCount - 1) / workerCount).coerceAtLeast(1)

        coroutineScope {
            val jobs = (0 until h step rowsPerChunk).map { startRow ->
                val endRow = (startRow + rowsPerChunk).coerceAtMost(h)
                async(Dispatchers.Default) {
                    val hdrY = merged.hdrY
                    val uPlane = merged.mergedU
                    val vPlane = merged.mergedV
                    for (y in startRow until endRow) {
                        val rowOff = y * w
                        val cy = (y ushr 1).coerceAtMost(ch - 1)
                        val cRowOff = cy * cw
                        val baseV = (y + 0.5f) / h.toFloat()

                        for (x in 0 until w) {
                            val idx = rowOff + x
                            val rawY = hdrY[idx].coerceAtLeast(0f)

                            // 1. Smooth dark-shadow lift keeping pure blacks anchored at 0.
                            val clampedForShadow = rawY.coerceIn(0f, 1f)
                            val darkWeight = (1f - clampedForShadow) * (1f - clampedForShadow)
                            val liftedY = rawY + safeShadowLift * rawY * darkWeight

                            // 2. Extended Reinhard global highlight compression.
                            val mappedY = (liftedY * (1f + liftedY * invWhiteSq)) / (1f + liftedY)

                            // 3. Subtle local detail preservation against 1/8-scale base luminance.
                            val baseU = (x + 0.5f) / w.toFloat()
                            val localBase = baseMap.sampleBilinear(baseU, baseV)
                            val detailRatio = ((liftedY + 0.03f) / (localBase + 0.03f)).coerceIn(0.70f, 1.40f)
                            val finalY = (mappedY * (1f + safeLocalContrast * (detailRatio - 1f)))
                                .coerceIn(0f, 1f)

                            // 4. Full-range BT.601 YUV -> RGB with gentle chroma preservation.
                            val cx = (x ushr 1).coerceAtMost(cw - 1)
                            val cIdx = cRowOff + cx
                            val u = uPlane[cIdx] * chromaSaturation
                            val v = vPlane[cIdx] * chromaSaturation

                            val r = (finalY + 1.402f * v).coerceIn(0f, 1f)
                            val g = (finalY - 0.344136f * u - 0.714136f * v).coerceIn(0f, 1f)
                            val b = (finalY + 1.772f * u).coerceIn(0f, 1f)

                            val ir = (r * 255f).roundToInt().coerceIn(0, 255)
                            val ig = (g * 255f).roundToInt().coerceIn(0, 255)
                            val ib = (b * 255f).roundToInt().coerceIn(0, 255)
                            outPixels[idx] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
                        }
                    }
                }
            }
            jobs.awaitAll()
        }

        return outPixels
    }

    private fun buildBlurredLuminanceBase(hdrY: FloatArray, width: Int, height: Int): FloatGrid {
        val bw = (width / BASE_DOWNSAMPLE).coerceIn(8, 256)
        val bh = (height / BASE_DOWNSAMPLE).coerceIn(8, 256)
        val grid = FloatArray(bw * bh)
        val scaleX = width.toFloat() / bw.toFloat()
        val scaleY = height.toFloat() / bh.toFloat()

        for (by in 0 until bh) {
            val sy = (by * scaleY).toInt().coerceIn(0, height - 1)
            val sRow = sy * width
            val bRow = by * bw
            for (bx in 0 until bw) {
                val sx = (bx * scaleX).toInt().coerceIn(0, width - 1)
                grid[bRow + bx] = hdrY[sRow + sx].coerceAtLeast(0f)
            }
        }

        val temp = FloatArray(bw * bh)
        val radius = 3
        repeat(2) {
            blurHorizontal(grid, temp, bw, bh, radius)
            blurVertical(temp, grid, bw, bh, radius)
        }
        return FloatGrid(bw, bh, grid)
    }

    private fun blurHorizontal(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val invKernel = 1f / (radius * 2 + 1).toFloat()
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (k in -radius..radius) {
                sum += src[row + k.coerceIn(0, w - 1)]
            }
            for (x in 0 until w) {
                dst[row + x] = sum * invKernel
                val outX = (x - radius).coerceIn(0, w - 1)
                val inX = (x + radius + 1).coerceIn(0, w - 1)
                sum += src[row + inX] - src[row + outX]
            }
        }
    }

    private fun blurVertical(src: FloatArray, dst: FloatArray, w: Int, h: Int, radius: Int) {
        val invKernel = 1f / (radius * 2 + 1).toFloat()
        for (x in 0 until w) {
            var sum = 0f
            for (k in -radius..radius) {
                sum += src[k.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                dst[y * w + x] = sum * invKernel
                val outY = (y - radius).coerceIn(0, h - 1)
                val inY = (y + radius + 1).coerceIn(0, h - 1)
                sum += src[inY * w + x] - src[outY * w + x]
            }
        }
    }

    private class FloatGrid(
        val width: Int,
        val height: Int,
        val data: FloatArray,
    ) {
        fun sampleBilinear(u: Float, v: Float): Float {
            val fx = (u * (width - 1)).coerceIn(0f, (width - 1).toFloat())
            val fy = (v * (height - 1)).coerceIn(0f, (height - 1).toFloat())
            val x0 = fx.toInt()
            val y0 = fy.toInt()
            val x1 = (x0 + 1).coerceAtMost(width - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val tx = fx - x0
            val ty = fy - y0

            val p00 = data[y0 * width + x0]
            val p10 = data[y0 * width + x1]
            val p01 = data[y1 * width + x0]
            val p11 = data[y1 * width + x1]

            val top = p00 + (p10 - p00) * tx
            val bottom = p01 + (p11 - p01) * tx
            return top + (bottom - top) * ty
        }
    }
}
