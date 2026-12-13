package com.mog30.prismcamera.core.processing.night

import com.mog30.prismcamera.core.camera.capability.CameraOpticalIntrinsics
import com.mog30.prismcamera.core.camera.capture.CapturedYuvFrame
import com.mog30.prismcamera.core.sensors.gyro.GyroRingBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-resolution integer translation `(dx, dy)` aligning an alternate frame onto the reference
 * frame: pixel `(x, y)` in reference corresponds to `(x + dx, y + dy)` in the alternate frame.
 */
data class FrameAlignment(
    val dx: Int,
    val dy: Int,
    val meanAbsoluteError: Float,
)

private class GrayPyramidLevel(
    val width: Int,
    val height: Int,
    val data: ByteArray,
)

/**
 * Gyroscope-assisted 3-level coarse-to-fine pyramidal L1/SAD translational aligner for handheld
 * Night Mode & Astro bursts.
 *
 * Uses exposure-normalized luminance matching so bracketed frames (e.g., -2 EV highlights and
 * +1.5 EV shadows) align accurately to the reference anchor.
 */
object FrameAligner {

    private const val COARSE_SEARCH_RADIUS = 8 // ±32px at full resolution (level 2 = 1/4 scale)
    private const val REFINE_SEARCH_RADIUS = 2
    private const val MAX_PRIOR_SHIFT_PX = 96

    /**
     * Estimates an initial full-resolution pixel translation `(priorDx, priorDy)` from gyroscope
     * orientation change between [refTimestampNs] and [altTimestampNs].
     */
    fun estimateGyroPriorShift(
        gyroBuffer: GyroRingBuffer?,
        refTimestampNs: Long,
        altTimestampNs: Long,
        width: Int,
        height: Int,
        intrinsics: CameraOpticalIntrinsics = CameraOpticalIntrinsics.DEFAULT,
    ): Pair<Int, Int> {
        if (gyroBuffer == null || refTimestampNs <= 0L || altTimestampNs <= 0L) return 0 to 0
        val qRef = gyroBuffer.sampleOrientationAt(refTimestampNs) ?: return 0 to 0
        val qAlt = gyroBuffer.sampleOrientationAt(altTimestampNs) ?: return 0 to 0

        val qRel = qRef.conjugate() * qAlt
        val (rx, ry, rz) = qRel.rotateVector(0f, 0f, 1f)
        if (rz <= 0.1f) return 0 to 0

        val shiftNormX = (rx / rz) * intrinsics.fxNorm
        val shiftNormY = (ry / rz) * intrinsics.fyNorm
        val dx = (shiftNormX * width).roundToInt().coerceIn(-MAX_PRIOR_SHIFT_PX, MAX_PRIOR_SHIFT_PX)
        val dy = (shiftNormY * height).roundToInt().coerceIn(-MAX_PRIOR_SHIFT_PX, MAX_PRIOR_SHIFT_PX)
        return dx to dy
    }

    /**
     * Aligns [alt] onto [ref] using an optional gyroscope prior `(priorDx, priorDy)`.
     */
    fun alignFrame(
        ref: CapturedYuvFrame,
        alt: CapturedYuvFrame,
        priorDx: Int = 0,
        priorDy: Int = 0,
    ): FrameAlignment {
        if (ref === alt || ref.width != alt.width || ref.height != alt.height) {
            return FrameAlignment(dx = 0, dy = 0, meanAbsoluteError = 0f)
        }
        val w = ref.width
        val h = ref.height
        if (w < 16 || h < 16) {
            return FrameAlignment(dx = 0, dy = 0, meanAbsoluteError = 0f)
        }

        val refL0 = GrayPyramidLevel(w, h, ref.yPlane)
        val altL0 = GrayPyramidLevel(w, h, alt.yPlane)

        // Gain factor normalizing alt luminance to ref luminance for bracketed frames.
        val lumGain = computeLuminanceGain(refL0, altL0)

        val refL1 = downsample2x(refL0)
        val altL1 = downsample2x(altL0)
        val refL2 = downsample2x(refL1)
        val altL2 = downsample2x(altL1)

        // Level 2 (1/4 resolution): coarse search around gyro prior.
        val (dx2, dy2, _) = searchBestShift(
            ref = refL2,
            alt = altL2,
            centerDx = priorDx / 4,
            centerDy = priorDy / 4,
            radius = COARSE_SEARCH_RADIUS,
            lumGain = lumGain,
            sampleStep = maxOf(1, minOf(refL2.width, refL2.height) / 48),
        )

        // Level 1 (1/2 resolution): medium refinement.
        val (dx1, dy1, _) = searchBestShift(
            ref = refL1,
            alt = altL1,
            centerDx = dx2 * 2,
            centerDy = dy2 * 2,
            radius = REFINE_SEARCH_RADIUS,
            lumGain = lumGain,
            sampleStep = maxOf(1, minOf(refL1.width, refL1.height) / 64),
        )

        // Level 0 (full resolution): pixel-accurate refinement.
        val (dx0, dy0, mae0) = searchBestShift(
            ref = refL0,
            alt = altL0,
            centerDx = dx1 * 2,
            centerDy = dy1 * 2,
            radius = REFINE_SEARCH_RADIUS,
            lumGain = lumGain,
            sampleStep = maxOf(1, minOf(refL0.width, refL0.height) / 80),
        )

        return FrameAlignment(dx = dx0, dy = dy0, meanAbsoluteError = mae0)
    }

    private fun downsample2x(src: GrayPyramidLevel): GrayPyramidLevel {
        val dstW = (src.width / 2).coerceAtLeast(1)
        val dstH = (src.height / 2).coerceAtLeast(1)
        val dst = ByteArray(dstW * dstH)
        val srcData = src.data
        val srcW = src.width
        for (y in 0 until dstH) {
            val sy = y * 2
            val row0 = sy * srcW
            val row1 = (sy + 1).coerceAtMost(src.height - 1) * srcW
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx = x * 2
                val sx1 = (sx + 1).coerceAtMost(srcW - 1)
                val sum = (srcData[row0 + sx].toInt() and 0xFF) +
                    (srcData[row0 + sx1].toInt() and 0xFF) +
                    (srcData[row1 + sx].toInt() and 0xFF) +
                    (srcData[row1 + sx1].toInt() and 0xFF)
                dst[dstRow + x] = (sum ushr 2).toByte()
            }
        }
        return GrayPyramidLevel(dstW, dstH, dst)
    }

    private fun computeLuminanceGain(ref: GrayPyramidLevel, alt: GrayPyramidLevel): Float {
        val stepX = maxOf(1, ref.width / 32)
        val stepY = maxOf(1, ref.height / 32)
        var sumRef = 0L
        var sumAlt = 0L
        var y = stepY / 2
        while (y < ref.height) {
            val row = y * ref.width
            var x = stepX / 2
            while (x < ref.width) {
                val r = ref.data[row + x].toInt() and 0xFF
                val a = alt.data[row + x].toInt() and 0xFF
                // Exclude clipped highlights from mean ratio estimation.
                if (r in 8..242 && a in 8..242) {
                    sumRef += r
                    sumAlt += a
                }
                x += stepX
            }
            y += stepY
        }
        if (sumAlt <= 0L || sumRef <= 0L) return 1f
        return (sumRef.toFloat() / sumAlt.toFloat()).coerceIn(0.2f, 5.0f)
    }

    private fun searchBestShift(
        ref: GrayPyramidLevel,
        alt: GrayPyramidLevel,
        centerDx: Int,
        centerDy: Int,
        radius: Int,
        lumGain: Float,
        sampleStep: Int,
    ): Triple<Int, Int, Float> {
        val w = ref.width
        val h = ref.height
        val marginX = maxOf(4, abs(centerDx) + radius + 2).coerceAtMost(w / 4)
        val marginY = maxOf(4, abs(centerDy) + radius + 2).coerceAtMost(h / 4)
        val startX = marginX
        val endX = (w - marginX).coerceAtLeast(startX + 1)
        val startY = marginY
        val endY = (h - marginY).coerceAtLeast(startY + 1)

        var bestDx = centerDx
        var bestDy = centerDy
        var bestMae = Float.POSITIVE_INFINITY

        val refData = ref.data
        val altData = alt.data

        for (dy in (centerDy - radius)..(centerDy + radius)) {
            for (dx in (centerDx - radius)..(centerDx + radius)) {
                var sad = 0f
                var count = 0
                var y = startY
                while (y < endY) {
                    val altY = y + dy
                    if (altY in 0 until h) {
                        val refRow = y * w
                        val altRow = altY * w
                        var x = startX
                        while (x < endX) {
                            val altX = x + dx
                            if (altX in 0 until w) {
                                val r = (refData[refRow + x].toInt() and 0xFF).toFloat()
                                val a = ((altData[altRow + altX].toInt() and 0xFF) * lumGain)
                                    .coerceIn(0f, 255f)
                                sad += abs(r - a)
                                count++
                            }
                            x += sampleStep
                        }
                    }
                    y += sampleStep
                }
                if (count > 0) {
                    val mae = sad / count.toFloat()
                    if (mae < bestMae) {
                        bestMae = mae
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
        }
        return Triple(bestDx, bestDy, if (bestMae.isFinite()) bestMae else 0f)
    }
}
