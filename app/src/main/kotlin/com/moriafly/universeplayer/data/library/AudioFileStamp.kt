package com.moriafly.universeplayer.data.library

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.CancellationException

internal data class AudioFileStamp(val sizeBytes: Long, val modifiedAtMillis: Long) {
    val isKnown: Boolean get() = sizeBytes > 0 && modifiedAtMillis > 0
}

internal fun ContentResolver.audioFileStamp(uri: Uri): AudioFileStamp {
    if (uri.scheme == "file") {
        return uri.path?.let { path ->
            val file = File(path)
            AudioFileStamp(file.length(), file.lastModified())
        } ?: AudioFileStamp(0, 0)
    }
    val mediaStore = uri.authority == MediaStore.AUTHORITY
    val modifiedColumn = if (mediaStore) MediaStore.MediaColumns.DATE_MODIFIED
    else DocumentsContract.Document.COLUMN_LAST_MODIFIED
    return try {
        query(uri, arrayOf(OpenableColumns.SIZE, modifiedColumn), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val size = cursor.getLong(0).coerceAtLeast(0)
            val modified = cursor.getLong(1).coerceAtLeast(0)
            AudioFileStamp(size, if (mediaStore) modified * 1_000L else modified)
        } ?: AudioFileStamp(0, 0)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        AudioFileStamp(0, 0)
    }
}

internal val Song.fileStamp: AudioFileStamp
    get() = AudioFileStamp(fileSizeBytes, fileModifiedAtMillis)
