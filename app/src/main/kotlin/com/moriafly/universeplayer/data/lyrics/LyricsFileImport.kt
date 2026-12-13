package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.moriafly.universeplayer.data.library.readLocalBytes
import com.moriafly.universeplayer.lyrics.decodeLyricFile

internal fun readImportedLyrics(context: Context, uri: Uri): String? {
    val bytes = readLocalBytes(context, uri) ?: return null
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment
    return decodeLyricFile(bytes, name)?.takeIf(::lyricSourceFits)
}
