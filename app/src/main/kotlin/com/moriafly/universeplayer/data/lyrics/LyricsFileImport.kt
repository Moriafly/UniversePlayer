package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.moriafly.universeplayer.data.library.readLocalBytes
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.decodeLyricsArchive
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
    val bitmapFile = subtitles.singleOrNull()?.let { file ->
        val extension = named.getValue(file)?.substringAfterLast('.', "")?.lowercase()
        if (extension in setOf("sup", "cdg")) file to requireNotNull(extension) else null
    }
    val decoded = when {
        index != null && subtitles.size == 2 -> {
            val pair = subtitles.first { it != index }
            readBitmapSubtitleLyrics(context, index, pair, "idx", modelDocuments)
        }
        bitmapFile != null -> readBitmapSubtitleLyrics(
            context, bitmapFile.first, null, bitmapFile.second, modelDocuments,
        )
        subtitles.size == 1 && modelDocuments.isEmpty() -> {
            val file = subtitles.single()
            val name = named.getValue(file)
            when (name?.substringAfterLast('.', "")?.lowercase()) {
                "osz", "oszl", "yargsong" -> readLyricsArchiveDocument(context, file, requireNotNull(name))
                "kfn", "kary" -> decodeLyricFile(
                    readLocalBytes(context, file, 64 * 1024 * 1024) ?: return null, name,
                )
                else -> decodeLyricFile(readLocalBytes(context, file) ?: return null, name)
            }
        }
        else -> null
    }
    return decoded?.takeIf(::lyricSourceFits)
}

private const val MAX_LYRIC_ARCHIVE_SIZE = 512L * 1024 * 1024

private suspend fun readLyricsArchiveDocument(context: Context, source: Uri, fileName: String): String? {
    val archive = File.createTempFile("lyrics-archive-", ".zip", context.cacheDir)
    try {
        val coroutine = currentCoroutineContext()
        context.contentResolver.openInputStream(source)?.use { input ->
            archive.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    coroutine.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_LYRIC_ARCHIVE_SIZE) return null
                    output.write(buffer, 0, count)
                }
            }
        } ?: return null
        coroutine.ensureActive()
        return decodeLyricsArchive(archive, fileName)
    } finally {
        archive.delete()
    }
}
