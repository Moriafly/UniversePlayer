package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.json.JSONArray

private const val ARCHIVE_ENTRY_LIMIT = 2048
private const val LYRIC_ENTRY_LIMIT = 2 * 1024 * 1024
private const val STREAM_EXPANSION_LIMIT = 64 * 1024 * 1024
private const val ARCHIVE_CANDIDATE_LIMIT = 32
private val archiveLyricExtensions = listOf(
    "lyricsfile.yaml", "lyricsfile.yml", "ttml", "ttml2", "dfxp", "itt", "lrc", "lrcx",
    "lrcutf8", "lrcv2", "alrc", "elrc", "eslrc", "spl", "yrc", "qrc", "krc", "trc",
    "mrc", "lyl", "lys", "lqe", "srt", "ass", "ssa", "vtt", "webvtt", "sbv"
)
private data class LyricArchiveEntry(val name: String, val path: String, val bytes: ByteArray)

// A seekable archive can skip media entirely. Never write or follow any member path.
internal fun parseOsuOrOpenLpArchive(
    file: File,
    decodeEntry: (String, ByteArray) -> String?
): String? = runCatching {
    ZipFile(file).use { zip ->
        if (zip.size() > ARCHIVE_ENTRY_LIMIT) return@use null
        val entries = zip.entries().asSequence().mapNotNull { entry ->
            archiveLeaf(entry.name)?.takeUnless { entry.isDirectory }
                ?.let { leaf -> Triple(entry, leaf, archivePriority(leaf)) }
        }.filter { it.third >= 0 }
            .sortedWith(compareBy({ it.third }, { it.first.name.lowercase() }, { it.first.name }))
            .take(ARCHIVE_CANDIDATE_LIMIT)
        var budget = 8 * LYRIC_ENTRY_LIMIT
        for ((entry, leaf, _) in entries) {
            if (budget <= 0) break
            if (entry.size !in 1..minOf(LYRIC_ENTRY_LIMIT, budget).toLong()) continue
            val bytes = zip.getInputStream(entry).use { readArchiveMember(it, minOf(LYRIC_ENTRY_LIMIT, budget)) }
                ?: continue
            budget -= bytes.size
            decodeArchiveEntry(LyricArchiveEntry(leaf, entry.name, bytes), decodeEntry)?.let { return@use it }
        }
        null
    }
}.getOrNull()

// Byte-array imports have no central-directory seeking. Enforce a global inflation budget,
// including skipped members: ZipInputStream otherwise inflates the entire skipped member.
internal fun parseOsuOrOpenLpArchive(
    bytes: ByteArray,
    decodeEntry: (String, ByteArray) -> String?
): String? = runCatching {
    if (bytes.size !in 4..STREAM_EXPANSION_LIMIT || bytes[0] != 0x50.toByte() || bytes[1] != 0x4b.toByte()) {
        return@runCatching null
    }
    val candidates = mutableListOf<LyricArchiveEntry>()
    var remaining = STREAM_EXPANSION_LIMIT
    var stored = 0
    val buffer = ByteArray(8192)
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        for (count in 0 until ARCHIVE_ENTRY_LIMIT) {
            val entry = zip.nextEntry ?: break
            val leaf = archiveLeaf(entry.name)
            val candidate = !entry.isDirectory && leaf != null && archivePriority(leaf) >= 0 &&
                candidates.size < ARCHIVE_CANDIDATE_LIMIT && entry.size <= LYRIC_ENTRY_LIMIT
            var output = if (candidate) ByteArrayOutputStream() else null
            while (true) {
                val read = zip.read(buffer, 0, minOf(buffer.size, remaining + 1))
                if (read < 0) break
                remaining -= read
                if (remaining < 0) return@runCatching null
                if (output != null) {
                    if (output.size() + read > LYRIC_ENTRY_LIMIT || stored + output.size() + read > 8 * LYRIC_ENTRY_LIMIT) {
                        output = null
                    } else {
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (leaf != null && output != null && output.size() > 0) {
                val member = output.toByteArray()
                stored += member.size
                candidates += LyricArchiveEntry(leaf, entry.name, member)
            }
        }
    }
    candidates.sortedWith(compareBy({ archivePriority(it.name) }, { it.path.lowercase() }, { it.path }))
        .firstNotNullOfOrNull { decodeArchiveEntry(it, decodeEntry) }
}.getOrNull()

private fun archiveLeaf(path: String): String? {
    if (path.length !in 1..1024 || path.startsWith('/') || path.contains('\\') ||
        path.any { it.code < 32 || it == ':' }
    ) return null
    val segments = path.split('/')
    return segments.last().takeIf { segments.none { it == ".." || it == "." || it.isEmpty() } }
}

private fun archivePriority(name: String): Int {
    val normalized = name.lowercase()
    if (normalized == "service_data.osj") return 0
    if (normalized.endsWith(".osj")) return 1
    val extensionIndex = archiveLyricExtensions.indexOfFirst { normalized.endsWith(".$it") }
    if (extensionIndex >= 0) return extensionIndex + 2
    // An explicitly named lyrics text sidecar is usable; notes/README files are not.
    return if (normalized == "lyrics.txt") archiveLyricExtensions.size + 2 else -1
}

private fun readArchiveMember(source: InputStream, limit: Int): ByteArray? {
    val target = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = source.read(buffer, 0, minOf(buffer.size, limit - target.size() + 1))
        if (count < 0) return target.toByteArray()
        if (target.size() + count > limit) return null
        target.write(buffer, 0, count)
    }
}

private fun decodeArchiveEntry(entry: LyricArchiveEntry, decodeEntry: (String, ByteArray) -> String?): String? =
    if (entry.name.endsWith(".osj", ignoreCase = true)) {
        decodeOpenLpSongs(entry.bytes)
    } else {
        decodeEntry(entry.name, entry.bytes)?.takeIf { it.isNotBlank() }
    }

private val openLpTag = Regex("""\{/?(?:br|b|s|i|u|sup|sub|p|st|r|g|bl|y|bk|w|o|pk|bu|l|nb|np)\}""", RegexOption.IGNORE_CASE)
private val openLpBreak = Regex("""\{br\}|<br\s*/?>""", RegexOption.IGNORE_CASE)
private val openLpChord = Regex("""\[(?:[A-G](?:#|b)?(?:(?:maj|min|dim|aug|sus|add|m)?\d{0,2})?(?:/[A-G](?:#|b)?)?|N\.C\.)\]""")

internal fun decodeOpenLpSongs(bytes: ByteArray): String? = runCatching {
    val json = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    // Android's JSON reader is recursive; reject excessively nested content before parsing.
    if (!hasBoundedJsonNesting(json)) return@runCatching null
    val service = JSONArray(json)
    val songs = mutableListOf<String>()
    for (itemIndex in 0 until service.length()) {
        val item = service.optJSONObject(itemIndex)?.optJSONObject("serviceitem") ?: continue
        val header = item.optJSONObject("header") ?: continue
        val plugin = header.optString("plugin").ifBlank { header.optString("name") }
        if (!plugin.equals("songs", ignoreCase = true)) continue
        val slides = item.optJSONArray("data") ?: continue
        val song = buildList {
            for (slideIndex in 0 until slides.length()) {
                val raw = slides.optJSONObject(slideIndex)?.opt("raw_slide") as? String ?: continue
                val lyric = raw.replace(openLpBreak, "\n").replace(openLpTag, "")
                    .replace(openLpChord, "").trim()
                if (lyric.isNotEmpty()) add(lyric)
            }
        }
        if (song.isNotEmpty()) songs += song.joinToString("\n\n")
    }
    songs.joinToString("\n\n").takeIf { it.isNotBlank() }
}.getOrNull()

private fun hasBoundedJsonNesting(value: String): Boolean {
    var depth = 0
    var quote: Char? = null
    var escaped = false
    for (ch in value) {
        if (quote != null) {
            if (escaped) escaped = false
            else if (ch == '\\') escaped = true
            else if (ch == quote) quote = null
        } else {
            // OpenLP writes standard JSON. Disallow Android JSON's comment and quote extensions.
            when (ch) {
                '"' -> quote = ch
                '/', '#', '\'' -> return false
                '{', '[' -> if (++depth > 64) return false
                '}', ']' -> if (--depth < 0) return false
                else -> Unit
            }
        }
    }
    return depth == 0 && quote == null
}
