package com.mog30.prismcamera.core.camera.capture

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PendingVideoEntry(
    val uri: Uri,
    val displayName: String,
    val pfd: ParcelFileDescriptor,
    val createdAtMillis: Long,
)

data class RecordedVideo(
    val uri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationMs: Long,
    val hasAudio: Boolean,
    val timestampMillis: Long,
)

class MediaStoreVideoSaver(
    private val contentResolver: ContentResolver,
) {
    suspend fun createPendingVideo(
        isSlowMotion: Boolean = false,
        timestampMillis: Long = System.currentTimeMillis(),
    ): PendingVideoEntry = withContext(Dispatchers.IO) {
        val displayName = buildDisplayName(isSlowMotion, timestampMillis)
        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, MIME_TYPE_MP4)
            put(MediaStore.Video.Media.RELATIVE_PATH, PRISM_RELATIVE_PATH)
            put(MediaStore.Video.Media.DATE_TAKEN, timestampMillis)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = contentResolver.insert(collection, contentValues)
            ?: throw IOException("Failed to create MediaStore video entry for $displayName")

        try {
            val pfd = contentResolver.openFileDescriptor(itemUri, "rw")
                ?: throw IOException("Failed to open file descriptor for $itemUri")
            PendingVideoEntry(
                uri = itemUri,
                displayName = displayName,
                pfd = pfd,
                createdAtMillis = timestampMillis,
            )
        } catch (t: Throwable) {
            runCatching { contentResolver.delete(itemUri, null, null) }
            throw t
        }
    }

    suspend fun publishVideo(
        entry: PendingVideoEntry,
        spec: VideoRecordingSpec,
        durationMs: Long,
    ): RecordedVideo = withContext(Dispatchers.IO) {
        runCatching { entry.pfd.close() }

        val publishValues = ContentValues().apply {
            put(MediaStore.Video.Media.IS_PENDING, 0)
            put(MediaStore.Video.Media.DURATION, durationMs)
        }
        contentResolver.update(entry.uri, publishValues, null, null)

        RecordedVideo(
            uri = entry.uri,
            displayName = entry.displayName,
            width = spec.size.width,
            height = spec.size.height,
            fps = spec.targetFps,
            durationMs = durationMs,
            hasAudio = spec.recordAudio,
            timestampMillis = entry.createdAtMillis,
        )
    }

    suspend fun discardPendingVideo(entry: PendingVideoEntry) = withContext(Dispatchers.IO) {
        runCatching { entry.pfd.close() }
        runCatching { contentResolver.delete(entry.uri, null, null) }
        Unit
    }

    suspend fun queryLatestVideoUri(): Uri? = withContext(Dispatchers.IO) {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(MediaStore.Video.Media._ID)
        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("$PRISM_RELATIVE_PATH%")
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        runCatching {
            contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        ContentUris.withAppendedId(collection, cursor.getLong(0))
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    private fun buildDisplayName(isSlowMotion: Boolean, timestampMillis: Long): String {
        val formatter = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
        val prefix = if (isSlowMotion) "PRISM_SLO" else "PRISM_VID"
        return "${prefix}_${formatter.format(Date(timestampMillis))}.mp4"
    }

    companion object {
        private const val MIME_TYPE_MP4 = "video/mp4"
        private val PRISM_RELATIVE_PATH = "${Environment.DIRECTORY_DCIM}/Prism"
    }
}
