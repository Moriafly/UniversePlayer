package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.moriafly.universeplayer.data.library.readLocalBytes
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.decodeLyricsArchive
import com.moriafly.universeplayer.lyrics.decodeOfficeLyrics
import com.moriafly.universeplayer.lyrics.decodeTabularLyrics
import com.moriafly.universeplayer.lyrics.MAX_TABULAR_LYRIC_BYTES
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun lyricsFileName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment

internal data class ImportedLyrics(
    val source: String,
    val audioTranscription: Boolean = false,
    val limited: Boolean = false,
)

internal suspend fun readImportedLyrics(
    context: Context,
    sources: List<Uri>,
    beforeAudioTranscription: suspend () -> Unit = {},
): ImportedLyrics? {
    if (sources.isEmpty() || sources.size > 4) return null
    val named = sources.associateWith { lyricsFileName(context, it) }
    val audio = sources.filter { named.getValue(it)?.substringAfterLast('.', "")?.lowercase() in audioLyricExtensions }
    if (audio.isNotEmpty()) {
        val file = audio.singleOrNull() ?: return null
        val models = sources.filter { it != file }
        if (models.size > 1) return null
        val model = models.singleOrNull()
        val name = named.getValue(file)
        return readAudioLyrics(context, file, requireNotNull(name), model, model?.let(named::get), beforeAudioTranscription)
            ?.takeIf { lyricSourceFits(it.source) }
    }
    val modelDocuments = sources.filter { named.getValue(it)?.endsWith(".traineddata", true) == true }
    val subtitles = sources.filterNot(modelDocuments::contains)
    val index = subtitles.singleOrNull { named.getValue(it)?.endsWith(".idx", true) == true }
    val bitmapFile = subtitles.singleOrNull()?.let { file ->
        val extension = named.getValue(file)?.substringAfterLast('.', "")?.lowercase()
        if (extension in setOf("sup", "cdg")) file to requireNotNull(extension) else null
    }
    val pdf = subtitles.singleOrNull()?.takeIf { named.getValue(it)?.endsWith(".pdf", true) == true }
    val decoded = when {
        index != null && subtitles.size == 2 -> {
            val pair = subtitles.first { it != index }
            readBitmapSubtitleLyrics(context, index, pair, "idx", modelDocuments)
        }
        bitmapFile != null -> readBitmapSubtitleLyrics(
            context, bitmapFile.first, null, bitmapFile.second, modelDocuments,
        )
        pdf != null -> withTemporaryLyricDocument(context, pdf, ".pdf", MAX_PDF_LYRIC_BYTES.toLong()) {
            readPdfDocumentLyrics(context, it, modelDocuments)
        }
        subtitles.size == 1 && modelDocuments.isEmpty() -> {
            val file = subtitles.single()
            val name = named.getValue(file)
            when (name?.substringAfterLast('.', "")?.lowercase()) {
                "osz", "oszl", "yargsong" -> withTemporaryLyricDocument(context, file, ".archive", MAX_LYRIC_ARCHIVE_SIZE) {
                    decodeLyricsArchive(it, requireNotNull(name))
                }
                "docx", "docm", "odt", "pages" -> withTemporaryLyricDocument(context, file, ".archive", MAX_LYRIC_DOC_SIZE) {
                    decodeOfficeLyrics(it, requireNotNull(name))
                }
                "xls", "xlsx", "xlsm", "xlsb", "ods", "numbers", "parquet", "feather", "avro", "dbf" ->
                    withTemporaryLyricDocument(context, file, ".data", MAX_TABULAR_LYRIC_BYTES) {
                        decodeTabularLyrics(it, requireNotNull(name))
                    }
                "doc" -> decodeLyricFile(
                    readLocalBytes(context, file, MAX_LYRIC_WORD_SIZE) ?: return null, name,
                )
                "kfn", "kary" -> decodeLyricFile(
                    readLocalBytes(context, file, 64 * 1024 * 1024) ?: return null, name,
                )
                else -> decodeLyricFile(readLocalBytes(context, file) ?: return null, name)
            }
        }
        else -> null
    }
    return decoded?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
}

private const val MAX_LYRIC_ARCHIVE_SIZE = 512L * 1024 * 1024
private const val MAX_LYRIC_DOC_SIZE = 128L * 1024 * 1024
private const val MAX_LYRIC_WORD_SIZE = 24 * 1024 * 1024

private suspend fun withTemporaryLyricDocument(
    context: Context,
    source: Uri,
    suffix: String,
    maxBytes: Long,
    read: suspend (File) -> String?,
): String? {
    val archive = File.createTempFile("lyrics-import-", suffix, context.cacheDir)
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
                    if (total > maxBytes) return null
                    output.write(buffer, 0, count)
                }
            }
        } ?: return null
        coroutine.ensureActive()
        return read(archive)
    } finally {
        archive.delete()
    }
}
