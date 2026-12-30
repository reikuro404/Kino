package com.reikuro.kino.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val displayName: String,
    val folderName: String,
    val folderPath: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateAddedSec: Long,
    val mimeType: String,
)

data class VideoFolder(
    val name: String,
    val path: String,
    val videos: List<VideoItem>,
) {
    val totalSize: Long get() = videos.sumOf { it.sizeBytes }
}

class MediaRepository(private val context: Context) {
    private val progressPrefs = context.getSharedPreferences("kino_progress", Context.MODE_PRIVATE)

    fun getSavedPosition(uri: String): Long = progressPrefs.getLong("pos:$uri", 0L)

    fun savePosition(uri: String, positionMs: Long, durationMs: Long) {
        val value = if (durationMs > 0 && positionMs >= durationMs - 3000) 0L else positionMs
        progressPrefs.edit().putLong("pos:$uri", value).apply()
    }

    suspend fun renameVideo(video: VideoItem, newTitle: String): Boolean = withContext(Dispatchers.IO) {
        val clean = newTitle.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "").trim()
        if (clean.isBlank()) return@withContext false
        val ext = video.displayName.substringAfterLast('.', "mp4")
        val newDisplay = if (clean.endsWith(".$ext", ignoreCase = true)) clean else "$clean.$ext"
        val values = android.content.ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, newDisplay)
            put(MediaStore.Video.Media.TITLE, clean.substringBeforeLast('.'))
        }
        context.contentResolver.update(video.uri, values, null, null) > 0
    }

    suspend fun deleteVideosDirect(videos: List<VideoItem>): Int = withContext(Dispatchers.IO) {
        var count = 0
        for (v in videos) {
            runCatching {
                if (context.contentResolver.delete(v.uri, null, null) > 0) count++
            }
        }
        count
    }

    suspend fun scanVideos(): List<VideoItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<VideoItem>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
        )

        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        context.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val wCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val hCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id)
                val displayName = cursor.getString(nameCol) ?: "Video $id"
                val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: displayName.substringBeforeLast('.')
                val folderName = cursor.getString(bucketCol) ?: "Internal Storage"
                val rawPath = cursor.getString(dataCol) ?: ""
                val folderPath = rawPath.substringBeforeLast('/', folderName)
                list += VideoItem(
                    id = id,
                    uri = uri,
                    title = title,
                    displayName = displayName,
                    folderName = folderName,
                    folderPath = folderPath,
                    durationMs = cursor.getLong(durCol),
                    sizeBytes = cursor.getLong(sizeCol),
                    width = cursor.getInt(wCol),
                    height = cursor.getInt(hCol),
                    dateAddedSec = cursor.getLong(dateCol),
                    mimeType = cursor.getString(mimeCol) ?: "video/*",
                )
            }
        }
        list
    }

    fun groupByFolder(videos: List<VideoItem>): List<VideoFolder> =
        videos.groupBy { it.folderName }
            .map { (name, items) -> VideoFolder(name = name, path = items.first().folderPath, videos = items) }
            .sortedBy { it.name.lowercase() }
}
