package com.mog30.prismcamera.core.camera.capture

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.ExifInterface
import android.media.Image
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CapturedPhoto(
    val uri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val timestampMillis: Long,
)

class MediaStorePhotoSaver(
    private val contentResolver: ContentResolver,
) {
    suspend fun saveJpeg(
        jpegBytes: ByteArray,
        width: Int,
        height: Int,
        timestampMillis: Long = System.currentTimeMillis(),
    ): CapturedPhoto = withContext(Dispatchers.IO) {
        val displayName = buildDisplayName(timestampMillis)
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, MIME_TYPE_JPEG)
            put(MediaStore.Images.Media.RELATIVE_PATH, PRISM_RELATIVE_PATH)
            put(MediaStore.Images.Media.DATE_TAKEN, timestampMillis)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = contentResolver.insert(collection, contentValues)
            ?: throw IOException("Failed to create MediaStore entry for $displayName")

        try {
            val outputStream = contentResolver.openOutputStream(itemUri)
                ?: throw IOException("Failed to open output stream for $itemUri")
            outputStream.use { stream ->
                stream.write(jpegBytes)
                stream.flush()
            }

            val publishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            contentResolver.update(itemUri, publishValues, null, null)

            CapturedPhoto(
                uri = itemUri,
                displayName = displayName,
                width = width,
                height = height,
                sizeBytes = jpegBytes.size.toLong(),
                timestampMillis = timestampMillis,
            )
        } catch (t: Throwable) {
            runCatching { contentResolver.delete(itemUri, null, null) }
            throw t
        }
    }

    suspend fun saveDng(
        characteristics: CameraCharacteristics,
        captureResult: TotalCaptureResult,
        rawImage: Image,
        jpegOrientationDegrees: Int,
        timestampMillis: Long = System.currentTimeMillis(),
    ): Uri = withContext(Dispatchers.IO) {
        val displayName = buildRawDisplayName(timestampMillis)
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, MIME_TYPE_DNG)
            put(MediaStore.Images.Media.RELATIVE_PATH, PRISM_RELATIVE_PATH)
            put(MediaStore.Images.Media.DATE_TAKEN, timestampMillis)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = contentResolver.insert(collection, contentValues)
            ?: throw IOException("Failed to create MediaStore DNG entry for $displayName")

        try {
            val outputStream = contentResolver.openOutputStream(itemUri)
                ?: throw IOException("Failed to open output stream for $itemUri")
            DngCreator(characteristics, captureResult).use { dngCreator ->
                dngCreator.setOrientation(degreesToExifOrientation(jpegOrientationDegrees))
                outputStream.use { stream ->
                    dngCreator.writeImage(stream, rawImage)
                    stream.flush()
                }
            }

            val publishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            contentResolver.update(itemUri, publishValues, null, null)
            itemUri
        } catch (t: Throwable) {
            runCatching { contentResolver.delete(itemUri, null, null) }
            throw t
        }
    }

    suspend fun queryLatestPhotoUri(): Uri? = withContext(Dispatchers.IO) {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("$PRISM_RELATIVE_PATH%")
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        runCatching {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        ContentUris.withAppendedId(collection, id)
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    private fun buildDisplayName(timestampMillis: Long): String {
        val formatter = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
        return "PRISM_${formatter.format(Date(timestampMillis))}.jpg"
    }

    private fun buildRawDisplayName(timestampMillis: Long): String {
        val formatter = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
        return "PRISM_RAW_${formatter.format(Date(timestampMillis))}.dng"
    }

    private fun degreesToExifOrientation(degrees: Int): Int =
        when (((degrees % 360) + 360) % 360) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270
            else -> ExifInterface.ORIENTATION_NORMAL
        }

    companion object {
        private const val MIME_TYPE_JPEG = "image/jpeg"
        private const val MIME_TYPE_DNG = "image/x-adobe-dng"
        private val PRISM_RELATIVE_PATH = "${Environment.DIRECTORY_DCIM}/Prism"
    }
}
