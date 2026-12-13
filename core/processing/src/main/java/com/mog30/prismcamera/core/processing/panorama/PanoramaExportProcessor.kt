package com.mog30.prismcamera.core.processing.panorama

import android.graphics.Bitmap
import com.mog30.prismcamera.core.camera.capture.CapturedPanoramaSequence
import com.mog30.prismcamera.core.camera.capture.CapturedPhoto
import com.mog30.prismcamera.core.camera.capture.MediaStorePhotoSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * End-to-end panorama stitching & MediaStore export coordinator powered by [PanoramaStitcher].
 * Always recycles the stitched [Bitmap] inside `try-finally`.
 */
class PanoramaExportProcessor(
    private val stitcher: PanoramaStitcher,
    private val mediaStorePhotoSaver: MediaStorePhotoSaver,
) {
    val activeBackend: StitchBackendKind
        get() = stitcher.backendKind

    suspend fun stitchAndSave(
        sequence: CapturedPanoramaSequence,
        onProgress: (stageLabel: String, fraction: Float) -> Unit = { _, _ -> },
    ): Result<CapturedPhoto> = runCatching {
        val stitched = stitcher.stitch(sequence, onProgress).getOrThrow()

        onProgress("Encoding panorama", 0.92f)
        val jpegBytes = withContext(Dispatchers.Default) {
            encodeArgbToJpeg(
                pixels = stitched.argbPixels,
                width = stitched.width,
                height = stitched.height,
            )
        }

        val saved = mediaStorePhotoSaver.saveJpeg(
            jpegBytes = jpegBytes,
            width = stitched.width,
            height = stitched.height,
        )
        onProgress("Done", 1.0f)
        saved
    }

    private fun encodeArgbToJpeg(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            ByteArrayOutputStream(width * height / 3).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.toByteArray()
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    companion object {
        private const val JPEG_QUALITY = 95
    }
}
