package com.moriafly.universeplayer.lyrics

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlin.math.roundToLong
import org.json.JSONException

/**
 * N-Editor v0.62.21 native project archive, verified against its distributed writer and schema:
 * https://github.com/Canon-73/n-editor/releases/tag/v0.62.21
 *
 * The writer emits format.json then project.json. Only read those members: inference audio,
 * external paths, and unapplied lyric-assignment drafts have no role in importing the score.
 */
internal fun decodeNEditorProjectLyrics(bytes: ByteArray): String? =
    if (bytes.size < 22) null else readNEditorProjectLyrics(ByteArrayInputStream(bytes))

internal fun decodeNEditorProjectLyrics(file: File): String? = try {
    if (!file.isFile || file.length() < 22) null else file.inputStream().use(::readNEditorProjectLyrics)
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

private fun readNEditorProjectLyrics(input: InputStream): String? {
    return try {
        val project = ZipInputStream(BufferedInputStream(NEditorPrefixBudget(input))).use { zip ->
            val formatEntry = zip.nextEntry ?: return null
            if (formatEntry.isDirectory || formatEntry.name != "format.json") return null
            val format = synthABounded(zip, 8 * 1024)?.let { synthAJson(it) } ?: return null
            if (format.opt("format") != "nep" || format.synthANumber("version") != 1.0) return null
            val projectEntry = zip.nextEntry ?: return null
            if (projectEntry.isDirectory || projectEntry.name != "project.json") return null
            synthABounded(zip, 4 * 1024 * 1024)?.let { synthAJson(it) } ?: return null
        }
        if (project.opt("version") !in setOf("1.0", "1.1")) return null
        val tracks = project.optJSONArray("tracks") ?: return null
        val voices = ArrayList<List<SynthANote>>()
        var count = 0
        for (track in tracks.synthAObjects(128)) {
            if (track.opt("kind") != "vocal") continue
            // Renderer adds this track timeline offset. Note.start_ms already includes the
            // clip move (saved after flushing edits), and never needs the clip start or tempo.
            val offset = track.synthANumber("audio_offset_ms") ?: 0.0
            val groups = LinkedHashMap<String?, MutableList<SynthANote>>()
            for (note in track.optJSONArray("notes").synthAObjects(SynthANotes)) {
                if (++count > SynthANotes) return null
                val text = (note.opt("lyric") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val begin = note.synthANumber("start_ms")?.plus(offset) ?: continue
                val length = note.synthANumber("duration_ms")?.takeIf { it > 0 } ?: continue
                val end = begin + length
                if (begin !in 0.0..86_400_000.0 || end !in begin..86_400_000.0) continue
                // Preserve the phrase gap at a native rest, but do not render it as a lyric.
                val lyric = if (text.equals("R", ignoreCase = true)) "sil" else text
                val clip = note.opt("clip_id") as? String
                if (!groups.containsKey(clip) && groups.size >= 256) return null
                groups.getOrPut(clip) { ArrayList() }.add(SynthANote(begin.roundToLong(), end.roundToLong(), lyric))
            }
            if (voices.size + groups.size > 256) return null
            voices += groups.values
        }
        synthATimedSource(voices)
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

// Physical-byte guard as well as independent inflated member budgets. Unlike a complete ZIP
// read this is independent of the audio/cache size after the project entry.
private class NEditorPrefixBudget(input: InputStream) : FilterInputStream(input) {
    private var remaining = 8 * 1024 * 1024

    override fun read(): Int {
        if (remaining <= 0) throw IOException("N-Editor project prefix exceeds import limit")
        return `in`.read().also { if (it >= 0) remaining-- }
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) throw IOException("N-Editor project prefix exceeds import limit")
        return `in`.read(bytes, offset, minOf(length, remaining)).also { if (it > 0) remaining -= it }
    }
}
