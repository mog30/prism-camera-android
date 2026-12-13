package com.mog30.prismcamera.core.processing.astro

import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import com.mog30.prismcamera.core.camera.capture.CapturedMultiFrameBurst
import com.mog30.prismcamera.core.camera.capture.CapturedPhoto
import com.mog30.prismcamera.core.camera.capture.MediaStorePhotoSaver
import com.mog30.prismcamera.core.processing.night.FrameAligner
import com.mog30.prismcamera.core.processing.night.FrameAlignment
import com.mog30.prismcamera.core.processing.night.HdrToneMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * End-to-end Astrophotography processor orchestrating star-field alignment, [AstroStacker]
 * accumulation ([AstroStackMode.STAR_STACK] or [AstroStackMode.LIGHT_TRAILS]), dark-sky-preserving
 * tone mapping, EXIF orientation stamping, and MediaStore JPEG persistence.
 */
class AstroStackProcessor(
    private val appContext: Context,
    private val mediaStorePhotoSaver: MediaStorePhotoSaver,
) {
    suspend fun processAndSave(
        burst: CapturedMultiFrameBurst,
        stackMode: AstroStackMode = AstroStackMode.STAR_STACK,
        onProgress: (stageLabel: String, fraction: Float) -> Unit = { _, _ -> },
    ): Result<CapturedPhoto> = runCatching {
        require(burst.frames.isNotEmpty()) { "Astro burst contains zero frames" }

        withContext(Dispatchers.Default) {
            val frames = burst.frames
            val alignments = if (stackMode == AstroStackMode.STAR_STACK && frames.size > 1) {
                onProgress("Aligning star field", 0.12f)
                val ref = frames[0]
                List(frames.size) { i ->
                    if (i == 0) {
                        FrameAlignment(0, 0, 0f)
                    } else {
                        val aligned = FrameAligner.alignFrame(ref = ref, alt = frames[i])
                        onProgress("Aligning star field", 0.12f + 0.28f * (i.toFloat() / frames.size))
                        aligned
                    }
                }
            } else {
                List(frames.size) { FrameAlignment(0, 0, 0f) }
            }

            val stageLabel = when (stackMode) {
                AstroStackMode.STAR_STACK -> "Stacking stars"
                AstroStackMode.LIGHT_TRAILS -> "Accumulating light trails"
            }
            onProgress(stageLabel, 0.45f)
            val stacked = AstroStacker.stackFrames(
                frames = frames,
                alignments = alignments,
                mode = stackMode,
            )

            onProgress("Developing sky contrast", 0.78f)
            val argbPixels = HdrToneMapper.toneMapToArgb(
                merged = stacked,
                shadowLift = 0.06f,
                localContrast = 0.26f,
                whitePoint = 2.2f,
                chromaSaturation = 1.12f,
            )

            onProgress("Saving astrophoto", 0.90f)
            val rawJpeg = encodeArgbToJpeg(argbPixels, stacked.width, stacked.height)
            val orientedJpeg = withContext(Dispatchers.IO) {
                stampExifOrientation(rawJpeg, burst.jpegOrientationDegrees)
            }

            val saved = mediaStorePhotoSaver.saveJpeg(
                jpegBytes = orientedJpeg,
                width = stacked.width,
                height = stacked.height,
            )
            onProgress("Done", 1.0f)
            saved
        }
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

    private fun stampExifOrientation(
        jpegBytes: ByteArray,
        orientationDegrees: Int,
    ): ByteArray {
        val exifOrientation = when (((orientationDegrees % 360) + 360) % 360) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270
            else -> ExifInterface.ORIENTATION_NORMAL
        }
        if (exifOrientation == ExifInterface.ORIENTATION_NORMAL) return jpegBytes

        val tempFile = runCatching {
            File.createTempFile("prism_astro_", ".jpg", appContext.cacheDir)
        }.getOrNull() ?: return jpegBytes

        return try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(jpegBytes)
                fos.flush()
            }
            val exif = ExifInterface(tempFile.absolutePath)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation.toString())
            exif.saveAttributes()
            tempFile.readBytes()
        } catch (_: Throwable) {
            jpegBytes
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    companion object {
        private const val JPEG_QUALITY = 95
    }
}
