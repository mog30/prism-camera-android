package com.mog30.prismcamera.core.camera.capture

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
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

    companion object {
        private const val MIME_TYPE_JPEG = "image/jpeg"
        private val PRISM_RELATIVE_PATH = "${Environment.DIRECTORY_DCIM}/Prism"
    }
}
