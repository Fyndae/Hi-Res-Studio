package com.hiresmic.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RecordingItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val durationMs: Long
)

data class RecordingsLoadResult(
    val items: List<RecordingItem>,
    val errorMessage: String? = null
)

class RecordingsRepository(private val context: Context) {

    suspend fun listRecordingsWithStatus(): RecordingsLoadResult = withContext(Dispatchers.IO) {
        val items = mutableListOf<RecordingItem>()
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DURATION
        )
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Audio.Media.IS_PENDING} = 0"
        val selectionArgs = arrayOf("Music/HiResMic%")
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        try {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collection, id)
                    items += RecordingItem(
                        id = id,
                        uri = uri,
                        displayName = cursor.getString(nameCol) ?: "recording.wav",
                        sizeBytes = cursor.getLong(sizeCol),
                        dateAddedSec = cursor.getLong(dateCol),
                        durationMs = cursor.getLong(durCol)
                    )
                }
            }
            RecordingsLoadResult(items = items)
        } catch (t: Throwable) {
            RecordingsLoadResult(
                items = emptyList(),
                errorMessage = "Could not query Music/HiResMic via MediaStore: ${t.message}"
            )
        }
    }

    suspend fun listRecordings(): List<RecordingItem> = listRecordingsWithStatus().items

    suspend fun deleteRecording(uri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val deleted = context.contentResolver.delete(uri, null, null)
            if (deleted > 0) Result.success(Unit)
            else Result.failure(IllegalStateException("Recording could not be deleted from MediaStore."))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
