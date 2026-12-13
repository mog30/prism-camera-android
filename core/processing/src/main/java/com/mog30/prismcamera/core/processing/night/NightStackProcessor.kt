package com.mog30.prismcamera.core.processing.night

import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import com.mog30.prismcamera.core.camera.capability.CameraOpticalIntrinsics
import com.mog30.prismcamera.core.camera.capture.CapturedMultiFrameBurst
import com.mog30.prismcamera.core.camera.capture.CapturedPhoto
import com.mog30.prismcamera.core.camera.capture.MediaStorePhotoSaver
import com.mog30.prismcamera.core.sensors.engine.CameraMotionSensorEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * End-to-end Night Mode computational photography processor:
 * 1. Gyroscope-seeded 3-level pyramidal L1/SAD alignment ([FrameAligner])
 * 2. Ghost-resistant exposure-normalized HDR+ temporal merging ([NightStackMerger])
 * 3. Filmic global + local tone mapping ([HdrToneMapper])
 * 4. EXIF-oriented JPEG encoding and MediaStore persistence ([MediaStorePhotoSaver])
 */
class NightStackProcessor(
    private val appContext: Context,
    private val mediaStorePhotoSaver: MediaStorePhotoSaver,
    private val sensorEngine: CameraMotionSensorEngine,
) {
    suspend fun processAndSave(
        burst: CapturedMultiFrameBurst,
        intrinsics: CameraOpticalIntrinsics = CameraOpticalIntrinsics.DEFAULT,
        onProgress: (stageLabel: String, fraction: Float) -> Unit = { _, _ -> },
    ): Result<CapturedPhoto> = runCatching {
        require(burst.frames.isNotEmpty()) { "Night burst contains zero frames" }

        withContext(Dispatchers.Default) {
            val frames = burst.frames
            val refIdx = NightStackMerger.selectReferenceIndex(frames)
            val ref = frames[refIdx]
            val gyroBuffer = sensorEngine.ringBuffer

            // 1. Align every frame onto the reference anchor.
            onProgress("Aligning frames", 0.10f)
            val alignments = ArrayList<FrameAlignment>(frames.size)
            for (i in frames.indices) {
                if (i == refIdx) {
                    alignments += FrameAlignment(dx = 0, dy = 0, meanAbsoluteError = 0f)
                } else {
                    val alt = frames[i]
                    val (priorDx, priorDy) = FrameAligner.estimateGyroPriorShift(
                        gyroBuffer = gyroBuffer,
                        refTimestampNs = ref.sensorTimestampNs,
                        altTimestampNs = alt.sensorTimestampNs,
                        width = ref.width,
                        height = ref.height,
                        intrinsics = intrinsics,
                    )
                    alignments += FrameAligner.alignFrame(
                        ref = ref,
                        alt = alt,
                        priorDx = priorDx,
                        priorDy = priorDy,
                    )
                }
                val alignFraction = 0.10f + 0.30f * ((i + 1).toFloat() / frames.size.toFloat())
                onProgress("Aligning frames", alignFraction)
            }

            // 2. Ghost-resistant multi-frame HDR+ merge.
            onProgress("Merging HDR stack", 0.45f)
            val merged = NightStackMerger.mergeAlignedFrames(
                referenceIndex = refIdx,
                frames = frames,
                alignments = alignments,
            )

            // 3. Global + local filmic tone mapping.
            onProgress("Tone mapping", 0.78f)
            val argbPixels = HdrToneMapper.toneMapToArgb(merged)

            // 4. Encode JPEG and recycle Bitmap immediately.
            onProgress("Saving photo", 0.90f)
            val rawJpeg = encodeArgbToJpeg(argbPixels, merged.width, merged.height)
            val orientedJpeg = withContext(Dispatchers.IO) {
                stampExifOrientation(rawJpeg, burst.jpegOrientationDegrees)
            }

            val saved = mediaStorePhotoSaver.saveJpeg(
                jpegBytes = orientedJpeg,
                width = merged.width,
                height = merged.height,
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
            File.createTempFile("prism_night_", ".jpg", appContext.cacheDir)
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
