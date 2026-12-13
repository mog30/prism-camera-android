package com.mog30.prismcamera.core.camera.capture

import android.net.Uri
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import java.nio.ByteBuffer

/**
 * Tightly packed planar copy of an `ImageFormat.YUV_420_888` frame extracted immediately inside
 * `Image.use {}` so hardware camera buffers are never retained or leaked.
 *
 * - [yPlane]: `width * height` unsigned luminance bytes
 * - [uPlane]: `(width / 2) * (height / 2)` unsigned Cb bytes
 * - [vPlane]: `(width / 2) * (height / 2)` unsigned Cr bytes
 */
class CapturedYuvFrame(
    val width: Int,
    val height: Int,
    val yPlane: ByteArray,
    val uPlane: ByteArray,
    val vPlane: ByteArray,
    val sensorTimestampNs: Long,
    val exposureTimeNs: Long,
    val iso: Int,
    val role: NightBracketRole,
) {
    val chromaWidth: Int get() = (width + 1) / 2
    val chromaHeight: Int get() = (height + 1) / 2
}

data class CapturedMultiFrameBurst(
    val mode: CaptureSessionMode,
    val frames: List<CapturedYuvFrame>,
    val jpegOrientationDegrees: Int,
    val sensorOrientationDegrees: Int,
    val facing: LensFacing,
    val optionalDngUri: Uri? = null,
)

sealed interface MultiFrameCaptureProgress {
    data object Idle : MultiFrameCaptureProgress

    data class Capturing(
        val capturedFrames: Int,
        val totalFrames: Int,
        val estimatedRemainingMs: Long,
    ) : MultiFrameCaptureProgress {
        val fraction: Float
            get() = if (totalFrames <= 0) 0f else (capturedFrames.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
    }

    data class Processing(
        val stageLabel: String,
        val progress: Float,
    ) : MultiFrameCaptureProgress

    data class Completed(
        val uri: Uri,
    ) : MultiFrameCaptureProgress

    data class Failed(
        val message: String,
    ) : MultiFrameCaptureProgress
}

/**
 * Pure plane extraction utility copying strided Camera2 `YUV_420_888` buffers into tightly packed
 * byte arrays without Android framework dependencies (enabling JVM unit testing).
 */
object YuvPlanePacker {

    fun packPlane(
        buffer: ByteBuffer,
        planeWidth: Int,
        planeHeight: Int,
        rowStride: Int,
        pixelStride: Int,
    ): ByteArray {
        require(planeWidth > 0 && planeHeight > 0) { "Plane dimensions must be positive" }
        require(rowStride >= planeWidth && pixelStride >= 1) {
            "Invalid strides: rowStride=$rowStride pixelStride=$pixelStride for width=$planeWidth"
        }

        val out = ByteArray(planeWidth * planeHeight)
        val duplicate = buffer.duplicate()
        val limit = duplicate.limit()

        if (pixelStride == 1 && rowStride == planeWidth) {
            duplicate.position(0)
            duplicate.get(out, 0, minOf(out.size, limit))
            return out
        }

        val rowBuffer = ByteArray(rowStride)
        var dstOffset = 0
        for (row in 0 until planeHeight) {
            val rowStart = row * rowStride
            if (rowStart >= limit) break
            val readable = minOf(rowStride, limit - rowStart)
            duplicate.position(rowStart)
            duplicate.get(rowBuffer, 0, readable)

            if (pixelStride == 1) {
                val copyLen = minOf(planeWidth, readable)
                System.arraycopy(rowBuffer, 0, out, dstOffset, copyLen)
            } else {
                var srcIdx = 0
                for (col in 0 until planeWidth) {
                    out[dstOffset + col] = if (srcIdx < readable) rowBuffer[srcIdx] else 0
                    srcIdx += pixelStride
                }
            }
            dstOffset += planeWidth
        }
        return out
    }
}
