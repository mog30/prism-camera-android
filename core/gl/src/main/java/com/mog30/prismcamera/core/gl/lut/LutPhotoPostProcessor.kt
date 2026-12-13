package com.mog30.prismcamera.core.gl.lut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import com.mog30.prismcamera.core.camera.capture.PhotoJpegPostProcessor
import com.mog30.prismcamera.core.camera.request.PortraitFocusMask
import com.mog30.prismcamera.core.gl.portrait.PortraitBokehMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Single-pass JPEG photo post-processor applying software Portrait Bokeh fallback (when active)
 * and/or the active 3D LUT filter in parallel horizontal strips on [Dispatchers.Default], while
 * strictly recycling [Bitmap] allocations and preserving camera EXIF orientation and metadata.
 */
class LutPhotoPostProcessor(
    private val appContext: Context,
    private val focusMaskProvider: () -> PortraitFocusMask = { PortraitFocusMask.DEFAULT },
) : PhotoJpegPostProcessor {

    private val lock = Any()
    private var activeFilter: LutFilterSpec = LutFilterSpec.NONE
    private var activeTable: Lut3dTable? = null
    private var bokehEnabled: Boolean = false
    private var bokehStrength: Float = 0f

    override val isProcessingActive: Boolean
        get() = synchronized(lock) {
            (activeFilter.isActive && activeTable != null) ||
                (bokehEnabled && bokehStrength > ACTIVE_EPSILON)
        }

    fun setLutFilter(
        filter: LutFilterSpec,
        customTable: Lut3dTable? = null,
    ) {
        val resolved = if (filter.isActive) {
            customTable ?: BuiltInLutLibrary.getTable(filter.presetId)
        } else {
            null
        }
        synchronized(lock) {
            activeFilter = filter
            activeTable = resolved
        }
    }

    fun setPortraitBokeh(
        enabled: Boolean,
        strength: Float,
    ) {
        synchronized(lock) {
            bokehEnabled = enabled
            bokehStrength = if (enabled) strength.coerceIn(0f, 1f) else 0f
        }
    }

    override suspend fun processJpeg(jpegBytes: ByteArray): ByteArray {
        val snapshot = synchronized(lock) {
            ProcessingConfig(
                lutTable = if (activeFilter.isActive) activeTable else null,
                lutIntensity = activeFilter.clampedIntensity,
                bokehStrength = if (bokehEnabled) bokehStrength else 0f,
            )
        }
        val hasLut = snapshot.lutTable != null && snapshot.lutIntensity > ACTIVE_EPSILON
        val hasBokeh = snapshot.bokehStrength > ACTIVE_EPSILON
        if ((!hasLut && !hasBokeh) || jpegBytes.isEmpty()) {
            return jpegBytes
        }

        return withContext(Dispatchers.Default) {
            val exifSnapshot = readPreservedExifTags(jpegBytes)
            val exifDegrees = exifOrientationToClockwiseDegrees(exifSnapshot[ExifInterface.TAG_ORIENTATION])
            val rawFocusMask = if (hasBokeh) {
                PortraitBokehMath.mapUprightMaskToRawBuffer(
                    uprightMask = focusMaskProvider(),
                    exifClockwiseDegrees = exifDegrees,
                )
            } else {
                PortraitFocusMask.DEFAULT
            }

            val decodeOptions = BitmapFactory.Options().apply {
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, decodeOptions)
                ?: return@withContext jpegBytes

            val reencoded = try {
                processBitmapInPlace(
                    bitmap = bitmap,
                    lutTable = if (hasLut) snapshot.lutTable else null,
                    lutIntensity = snapshot.lutIntensity,
                    bokehStrength = if (hasBokeh) snapshot.bokehStrength else 0f,
                    rawFocusMask = rawFocusMask,
                )
                ByteArrayOutputStream(jpegBytes.size).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                    out.toByteArray()
                }
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }

            if (exifSnapshot.isEmpty()) {
                reencoded
            } else {
                withContext(Dispatchers.IO) {
                    injectExifTags(reencoded, exifSnapshot)
                }
            }
        }
    }

    private suspend fun processBitmapInPlace(
        bitmap: Bitmap,
        lutTable: Lut3dTable?,
        lutIntensity: Float,
        bokehStrength: Float,
        rawFocusMask: PortraitFocusMask,
    ) {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val blurBuffer: BlurredBackground? = if (bokehStrength > ACTIVE_EPSILON) {
            buildBlurredBackground(bitmap, bokehStrength)
        } else {
            null
        }

        val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, MAX_WORKERS)
        val rowsPerChunk = ((height + workerCount - 1) / workerCount).coerceAtLeast(1)
        val invWidth = 1f / width.toFloat()
        val invHeight = 1f / height.toFloat()

        coroutineScope {
            val jobs = (0 until height step rowsPerChunk).map { startRow ->
                val endRow = (startRow + rowsPerChunk).coerceAtMost(height)
                async(Dispatchers.Default) {
                    val rgbScratch = FloatArray(3)
                    for (y in startRow until endRow) {
                        val v = (y + 0.5f) * invHeight
                        val rowOffset = y * width
                        for (x in 0 until width) {
                            val idx = rowOffset + x
                            val argb = pixels[idx]
                            val a = argb and 0xFF000000.toInt()
                            var r = ((argb ushr 16) and 0xFF) * INV_255
                            var g = ((argb ushr 8) and 0xFF) * INV_255
                            var b = (argb and 0xFF) * INV_255

                            if (blurBuffer != null) {
                                val u = (x + 0.5f) * invWidth
                                val coc = PortraitBokehMath.computeCircleOfConfusion(
                                    u = u,
                                    v = v,
                                    mask = rawFocusMask,
                                    bokehStrength = bokehStrength,
                                )
                                if (coc > 0.01f) {
                                    blurBuffer.sampleBilinear(u, v, rgbScratch)
                                    val blend = ((coc - 0.01f) / 0.24f).coerceIn(0f, 1f)
                                    val invBlend = 1f - blend
                                    r = r * invBlend + rgbScratch[0] * blend
                                    g = g * invBlend + rgbScratch[1] * blend
                                    b = b * invBlend + rgbScratch[2] * blend
                                }
                            }

                            if (lutTable != null) {
                                lutTable.sampleTrilinear(r, g, b, lutIntensity, rgbScratch)
                                r = rgbScratch[0]
                                g = rgbScratch[1]
                                b = rgbScratch[2]
                            }

                            val outR = (r * 255f).roundToInt().coerceIn(0, 255)
                            val outG = (g * 255f).roundToInt().coerceIn(0, 255)
                            val outB = (b * 255f).roundToInt().coerceIn(0, 255)
                            pixels[idx] = a or (outR shl 16) or (outG shl 8) or outB
                        }
                    }
                }
            }
            jobs.awaitAll()
        }

        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    }

    private fun buildBlurredBackground(
        source: Bitmap,
        bokehStrength: Float,
    ): BlurredBackground {
        val smallW = (source.width / BLUR_DOWNSAMPLE).coerceIn(32, MAX_BLUR_DIM)
        val smallH = (source.height / BLUR_DOWNSAMPLE).coerceIn(32, MAX_BLUR_DIM)
        val scaled = Bitmap.createScaledBitmap(source, smallW, smallH, true)
        val buf = IntArray(smallW * smallH)
        try {
            scaled.getPixels(buf, 0, smallW, 0, 0, smallW, smallH)
        } finally {
            if (scaled !== source && !scaled.isRecycled) {
                scaled.recycle()
            }
        }

        val radius = (2 + (bokehStrength * 10f).roundToInt()).coerceIn(2, 12)
        val temp = IntArray(smallW * smallH)
        // Two separable box blur passes approximate a smooth optical Gaussian bokeh disc in O(W*H).
        repeat(2) {
            boxBlurHorizontal(buf, temp, smallW, smallH, radius)
            boxBlurVertical(temp, buf, smallW, smallH, radius)
        }
        return BlurredBackground(width = smallW, height = smallH, pixels = buf)
    }

    private fun boxBlurHorizontal(
        src: IntArray,
        dst: IntArray,
        width: Int,
        height: Int,
        radius: Int,
    ) {
        val kernel = radius * 2 + 1
        for (y in 0 until height) {
            val row = y * width
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val px = src[row + k.coerceIn(0, width - 1)]
                sumR += (px ushr 16) and 0xFF
                sumG += (px ushr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (x in 0 until width) {
                dst[row + x] = (0xFF shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)
                val removeX = (x - radius).coerceIn(0, width - 1)
                val addX = (x + radius + 1).coerceIn(0, width - 1)
                val pxOut = src[row + removeX]
                val pxIn = src[row + addX]
                sumR += ((pxIn ushr 16) and 0xFF) - ((pxOut ushr 16) and 0xFF)
                sumG += ((pxIn ushr 8) and 0xFF) - ((pxOut ushr 8) and 0xFF)
                sumB += (pxIn and 0xFF) - (pxOut and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(
        src: IntArray,
        dst: IntArray,
        width: Int,
        height: Int,
        radius: Int,
    ) {
        val kernel = radius * 2 + 1
        for (x in 0 until width) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val px = src[k.coerceIn(0, height - 1) * width + x]
                sumR += (px ushr 16) and 0xFF
                sumG += (px ushr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (y in 0 until height) {
                dst[y * width + x] = (0xFF shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)
                val removeY = (y - radius).coerceIn(0, height - 1)
                val addY = (y + radius + 1).coerceIn(0, height - 1)
                val pxOut = src[removeY * width + x]
                val pxIn = src[addY * width + x]
                sumR += ((pxIn ushr 16) and 0xFF) - ((pxOut ushr 16) and 0xFF)
                sumG += ((pxIn ushr 8) and 0xFF) - ((pxOut ushr 8) and 0xFF)
                sumB += (pxIn and 0xFF) - (pxOut and 0xFF)
            }
        }
    }

    private class BlurredBackground(
        val width: Int,
        val height: Int,
        val pixels: IntArray,
    ) {
        fun sampleBilinear(u: Float, v: Float, outRgb: FloatArray) {
            val fx = (u * (width - 1)).coerceIn(0f, (width - 1).toFloat())
            val fy = (v * (height - 1)).coerceIn(0f, (height - 1).toFloat())
            val x0 = fx.toInt()
            val y0 = fy.toInt()
            val x1 = (x0 + 1).coerceAtMost(width - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val tx = fx - x0
            val ty = fy - y0

            val p00 = pixels[y0 * width + x0]
            val p10 = pixels[y0 * width + x1]
            val p01 = pixels[y1 * width + x0]
            val p11 = pixels[y1 * width + x1]

            val w00 = (1f - tx) * (1f - ty)
            val w10 = tx * (1f - ty)
            val w01 = (1f - tx) * ty
            val w11 = tx * ty

            outRgb[0] = (
                ((p00 ushr 16) and 0xFF) * w00 +
                    ((p10 ushr 16) and 0xFF) * w10 +
                    ((p01 ushr 16) and 0xFF) * w01 +
                    ((p11 ushr 16) and 0xFF) * w11
                ) * INV_255
            outRgb[1] = (
                ((p00 ushr 8) and 0xFF) * w00 +
                    ((p10 ushr 8) and 0xFF) * w10 +
                    ((p01 ushr 8) and 0xFF) * w01 +
                    ((p11 ushr 8) and 0xFF) * w11
                ) * INV_255
            outRgb[2] = (
                (p00 and 0xFF) * w00 +
                    (p10 and 0xFF) * w10 +
                    (p01 and 0xFF) * w01 +
                    (p11 and 0xFF) * w11
                ) * INV_255
        }
    }

    private fun exifOrientationToClockwiseDegrees(rawOrientation: String?): Int =
        when (rawOrientation?.toIntOrNull()) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }

    private fun readPreservedExifTags(jpegBytes: ByteArray): Map<String, String> = runCatching {
        val exif = ExifInterface(ByteArrayInputStream(jpegBytes))
        buildMap {
            for (tag in PRESERVED_EXIF_TAGS) {
                val value = exif.getAttribute(tag)
                if (value != null) {
                    put(tag, value)
                }
            }
        }
    }.getOrDefault(emptyMap())

    private fun injectExifTags(
        jpegBytes: ByteArray,
        tags: Map<String, String>,
    ): ByteArray {
        val tempFile = runCatching {
            File.createTempFile("prism_lut_", ".jpg", appContext.cacheDir)
        }.getOrNull() ?: return jpegBytes

        return try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(jpegBytes)
                fos.flush()
            }
            val exif = ExifInterface(tempFile.absolutePath)
            tags.forEach { (tag, value) -> exif.setAttribute(tag, value) }
            exif.saveAttributes()
            tempFile.readBytes()
        } catch (_: Throwable) {
            jpegBytes
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private data class ProcessingConfig(
        val lutTable: Lut3dTable?,
        val lutIntensity: Float,
        val bokehStrength: Float,
    )

    companion object {
        private const val ACTIVE_EPSILON = 0.001f
        private const val JPEG_QUALITY = 95
        private const val INV_255 = 1f / 255f
        private const val MAX_WORKERS = 6
        private const val BLUR_DOWNSAMPLE = 6
        private const val MAX_BLUR_DIM = 720

        private val PRESERVED_EXIF_TAGS = arrayOf(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_ISO_SPEED_RATINGS,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_FLASH,
        )
    }
}
