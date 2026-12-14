package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.library.MAX_LOCAL_TEXT_BYTES
import com.moriafly.universeplayer.lyrics.exportedLyricSource
import com.moriafly.universeplayer.lyrics.lyricsFormat
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LyricsExportRequest(
    val token: UUID,
    val filename: String,
    val mimeType: String,
)

internal fun lyricSourceFits(source: String): Boolean =
    source.length <= MAX_LOCAL_TEXT_BYTES &&
        (source.length <= MAX_LOCAL_TEXT_BYTES / 3 || source.toByteArray(Charsets.UTF_8).size <= MAX_LOCAL_TEXT_BYTES)

internal class LyricsEditorFiles(private val context: Context) {
    private val mutex = Mutex()
    private val drafts = PlayerStorage.active(context).files("lyrics_drafts")
    private val exports = File(context.cacheDir, "lyrics_exports")

    suspend fun readDraft(id: UUID): String? = access {
        val file = AtomicFile(File(drafts, id.toString()))
        try {
            file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: FileNotFoundException) {
            null
        }
    }

    suspend fun writeDraft(id: UUID, source: String?) = access {
        val file = AtomicFile(File(drafts, id.toString()))
        if (source == null) {
            file.delete()
        } else {
            check(drafts.isDirectory || drafts.mkdirs())
            val output = file.startWrite()
            try {
                output.write(source.toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
        }
    }

    suspend fun prepareExport(title: String, source: String): LyricsExportRequest = access {
        check(exports.isDirectory || exports.mkdirs())
        val token = UUID.randomUUID()
        val format = lyricsFormat(source)
        val safeName = title.map { if (it in "/\\:*?\"<>|" || it.isISOControl()) '_' else it }
            .joinToString("").trim().trim('.').take(100).ifBlank { "lyrics" }
        File(exports, token.toString()).writeText(exportedLyricSource(source), Charsets.UTF_8)
        LyricsExportRequest(token, "$safeName.${format.extension}", format.mimeType)
    }

    suspend fun completeExport(token: UUID, uri: Uri?) = access {
        val staging = File(exports, token.toString())
        if (uri == null) {
            staging.delete()
            return@access
        }
        staging.inputStream().use { input ->
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output -> input.copyTo(output) }
        }
        staging.delete()
    }

    private suspend fun <T> access(action: () -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) { action() }
    }
}
