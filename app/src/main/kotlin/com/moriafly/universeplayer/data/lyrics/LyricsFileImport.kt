package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.moriafly.universeplayer.data.library.readLocalBytes
import com.moriafly.universeplayer.lyrics.decodeLyricFile

internal fun lyricsFileName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment

internal suspend fun readImportedLyrics(context: Context, sources: List<Uri>): String? {
    if (sources.isEmpty() || sources.size > 4) return null
    val named = sources.associateWith { lyricsFileName(context, it) }
    val modelDocuments = sources.filter { named.getValue(it)?.endsWith(".traineddata", true) == true }
    val subtitles = sources.filterNot(modelDocuments::contains)
    val index = subtitles.singleOrNull { named.getValue(it)?.endsWith(".idx", true) == true }
    val sup = subtitles.singleOrNull { named.getValue(it)?.endsWith(".sup", true) == true }
    val decoded = when {
        index != null && subtitles.size == 2 -> {
            val pair = subtitles.first { it != index }
            readBitmapSubtitleLyrics(context, index, pair, "idx", modelDocuments)
        }
        sup != null && subtitles.size == 1 -> readBitmapSubtitleLyrics(context, sup, null, "sup", modelDocuments)
        subtitles.size == 1 && modelDocuments.isEmpty() -> {
            val file = subtitles.single()
            val bytes = readLocalBytes(context, file) ?: return null
            decodeLyricFile(bytes, named.getValue(file))
        }
        else -> null
    }
    return decoded?.takeIf(::lyricSourceFits)
}
