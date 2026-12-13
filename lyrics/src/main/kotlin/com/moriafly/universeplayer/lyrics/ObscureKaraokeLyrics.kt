package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val ObscureSourceLimit = 1024 * 1024
private const val ObscureCueLimit = 10_000
private const val ObscureMaximumSeconds = 604_800.0

/**
 * Native Bilibili BCC timed caption JSON: seconds and caption text, not danmaku.
 * See https://github.com/Sofronio/BilibiliSubtitle2Srt for a native consumer.
 */
internal fun decodeBccLyrics(source: String): String? {
    val rows = lyricJson(source)?.optJSONArray("body") ?: return null
    if (rows.length() !in 1..ObscureCueLimit) return null
    val lines = ArrayList<LyricLine>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: return null
        val from = row.seconds("from") ?: return null
        val to = row.seconds("to")?.takeIf { it >= from } ?: return null
        val content = row.opt("content") as? String ?: return null
        if (content.isNotBlank()) lines += LyricLine(
            from.ms(), content.replace("\r\n", "\n").replace('\r', '\n'), endMillis = to.ms(),
        )
    }
    return karaokeImportSource(lines)
}

/**
 * KAI 1.0 lyric projection. Reads only root song.json, never inflates stems nor opens any file
 * referenced by the descriptor. Cue times use the archival vocal timeline plus its explicit offset;
 * MP3 encoder delay is a stem playback concern, not a lyric offset.
 * Format: monteslu, CC BY 4.0, https://github.com/monteslu/kai-file-spec/blob/6191ae573d4226743077edf715d69f0378516f37/KAI-File-Format-v1.0.md
 */
internal fun readKaiKaraokeLyrics(file: File): String? {
    if (file.length() !in 22L..(512L * 1024 * 1024)) return null
    val descriptor = try {
        if (!hasSmallKaiDirectory(file)) return null
        ZipFile(file).use { zip ->
            if (zip.size() !in 1..256) return null
            val entries = zip.entries().asSequence().filter { it.name == "song.json" }.toList()
            val entry = entries.singleOrNull() ?: return null
            if (entry.isDirectory || entry.size !in 1L..ObscureSourceLimit.toLong()) return null
            zip.getInputStream(entry).use { stream ->
                val buffer = ByteArray(entry.size.toInt())
                var offset = 0
                while (offset < buffer.size) {
                    val amount = stream.read(buffer, offset, buffer.size - offset)
                    if (amount <= 0) return null
                    offset += amount
                }
                if (stream.read() != -1 || CRC32().apply { update(buffer) }.value != entry.crc) return null
                strictLyricText(buffer, Charsets.UTF_8)
            }
        }
    } catch (_: IOException) {
        return null
    } ?: return null
    val song = lyricJson(descriptor) ?: return null
    if (song.opt("kai_version") != "1.0") return null
    val offset = song.optJSONObject("timing")?.opt("offset_sec")
    val shift = when (offset) {
        null, JSONObject.NULL -> 0.0
        is Number -> offset.toDouble().takeIf { it.isFinite() && kotlin.math.abs(it) <= ObscureMaximumSeconds } ?: return null
        else -> return null
    }
    val rows = song.optJSONArray("lines") ?: return null
    if (rows.length() !in 1..ObscureCueLimit) return null
    val lyrics = ArrayList<LyricLine>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        if (row.optBoolean("disabled", false)) continue
        val text = (row.opt("text") as? String)?.takeIf(String::isNotBlank) ?: continue
        val start = row.seconds("start") ?: continue
        val end = row.seconds("end")?.takeIf { it >= start } ?: continue
        val first = (start + shift).ms().coerceAtLeast(0)
        val last = (end + shift).ms()
        if (last < first) continue
        val words = row.optJSONArray("word_timing")?.let { kaiWordBounds(text, it, start, end, shift) }.orEmpty()
        lyrics += LyricLine(first, text, words, endMillis = last)
    }
    return karaokeImportSource(lyrics)
}

// Validate the small, single-disk directory before ZipFile reads its central-directory bytes.
private fun hasSmallKaiDirectory(file: File): Boolean = RandomAccessFile(file, "r").use { input ->
    val length = input.length()
    val tail = ByteArray(minOf(length, 65_557L).toInt())
    if (tail.size < 22) return@use false
    input.seek(length - tail.size)
    input.readFully(tail)
    for (i in tail.size - 22 downTo 0) {
        if (tail[i] != 0x50.toByte() || tail[i + 1] != 0x4B.toByte() ||
            tail[i + 2] != 0x05.toByte() || tail[i + 3] != 0x06.toByte()
        ) continue
        fun u16(offset: Int): Int = (tail[i + offset].toInt() and 255) or
            ((tail[i + offset + 1].toInt() and 255) shl 8)
        if (i + 22 + u16(20) != tail.size) continue
        val entries = u16(10)
        val directorySize = u16(12).toLong() + (u16(14).toLong() shl 16)
        val directoryOffset = u16(16).toLong() + (u16(18).toLong() shl 16)
        return@use u16(4) == 0 && u16(6) == 0 && entries in 1..256 && u16(8) == entries &&
            directorySize in (46L * entries)..(2L * 1024 * 1024) &&
            directoryOffset + directorySize == length - tail.size + i
    }
    false
}

private val kaiToken = Regex("[^\\s\\p{Z}]+")
private fun kaiWordBounds(text: String, pairs: JSONArray, start: Double, end: Double, shift: Double): List<LyricWord>? {
    if (pairs.length() !in 1..1_024) return null
    val tokens = kaiToken.findAll(text).take(1_025).toList()
    if (tokens.size != pairs.length()) return null
    var previous = -1.0
    return tokens.mapIndexed { i, token ->
        val pair = pairs.optJSONArray(i)?.takeIf { it.length() == 2 } ?: return null
        val relativeStart = (pair.opt(0) as? Number)?.toDouble()
            ?.takeIf { it >= 0 && it >= previous && it <= end - start + 0.001 } ?: return null
        val relativeEnd = (pair.opt(1) as? Number)?.toDouble()
            ?.takeIf { it >= relativeStart && it <= end - start + 0.001 } ?: return null
        previous = relativeStart
        LyricWord(
            (start + shift + relativeStart).ms().coerceAtLeast(0),
            token.range.first, token.range.last + 1,
            (start + shift + relativeEnd).coerceAtMost(end + shift).ms().coerceAtLeast(0),
        )
    }
}

private val kleTimeTag = Regex("\\[(?:(\\d{1,3}):([0-5]\\d)(?:[.:](\\d{1,3}))?|--:--)]")
private val kleOldTimeTag = Regex("<(\\d{1,9})(?:\\|[^<>\\r\\n]{0,256})?>")
private val kleMediaTag = Regex("\\{[^{}\\r\\n]*}")
private val kleEntity = Regex("&(?:lt|gt|amp);")

/**
 * Karaoke Lyrics Editor v1 .kleproj = Qt 4.5 QMap<int, QString>, big endian, signature BONIFACI.
 * Its editor text has individual timestamp markers, including optional empty end markers.
 * Format references: gyunaev/karlyriceditor project.cpp, project.h, editor.cpp; Qt QDataStream.
 */
internal fun decodeKleProjectLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 28..ObscureSourceLimit) return null
    val data = ByteBuffer.wrap(bytes)
    val count = data.int
    if (count !in 1..512) return null
    val seen = HashSet<Int>()
    var signature: String? = null
    var modern: String? = null
    var old: String? = null
    repeat(count) {
        if (data.remaining() < 8) return null
        val field = data.int
        val size = data.int
        if (!seen.add(field)) return null
        if (size == -1) return@repeat
        if (size < 0 || size > data.remaining() || size % 2 != 0) return null
        if (field in setOf(0, 3, 8)) {
            val value = ByteArray(size).also { data.get(it) }
            val text = strictLyricText(value, Charsets.UTF_16BE) ?: return null
            when (field) {
                0 -> signature = text
                3 -> old = text
                8 -> modern = text
            }
        } else {
            data.position(data.position() + size)
        }
    }
    if (signature != "BONIFACI" || data.hasRemaining()) return null
    val modernText = modern?.takeIf(String::isNotBlank)
    val oldText = old?.takeIf(String::isNotBlank)
    val source = modernText ?: oldText ?: return null
    val isOld = modernText == null
    val lines = ArrayList<LyricLine>()
    for (raw in source.lineSequence().take(ObscureCueLimit + 1)) {
        if (lines.size >= ObscureCueLimit) return null
        if (raw.isBlank() || raw.trimStart().startsWith('#')) continue
        val lyric = kleMediaTag.replace(raw, "")
        val marks = (if (isOld) kleOldTimeTag else kleTimeTag).findAll(lyric).take(1_025).toList()
        if (marks.size > 1_024) return null
        fun content(rawText: String): String = if (!isOld) rawText else kleEntity.replace(rawText) {
            when (it.value) { "&lt;" -> "<"; "&gt;" -> ">"; else -> "&" }
        }
        if (marks.isEmpty()) {
            val plain = content(lyric)
            if (plain.isNotBlank()) lines += LyricLine(-1L, plain)
            continue
        }
        val timed = marks.map { match ->
            if (isOld) match.groupValues[1].toLong()
            else match.groupValues[1].takeIf(String::isNotEmpty)?.toLong()?.let { minute ->
                minute * 60_000 + match.groupValues[2].toLong() * 1_000 +
                    match.groupValues[3].padEnd(3, '0').toLong()
            }
        }
        val words = ArrayList<LyricWord>()
        var lastUsed: Int? = null
        var begin: Long? = null
        val text = buildString {
            append(content(lyric.substring(0, marks.first().range.first)))
            for ((i, mark) in marks.withIndex()) {
                val segment = content(lyric.substring(mark.range.last + 1, marks.getOrNull(i + 1)?.range?.first ?: lyric.length))
                val position = length
                append(segment)
                if (segment.isBlank()) continue
                lastUsed = i
                val time = timed[i] ?: continue
                if (begin == null) begin = time
                words += LyricWord(time, position, length, timed.getOrNull(i + 1)?.takeIf { it >= time })
            }
        }
        val end = lastUsed?.let { timed.getOrNull(it + 1) }
        if (text.isNotBlank()) lines += LyricLine(begin ?: -1L, text, words, endMillis = end)
    }
    return karaokeImportSource(lines)
}

private fun JSONObject.seconds(key: String): Double? = (opt(key) as? Number)?.toDouble()
    ?.takeIf { it.isFinite() && it in 0.0..ObscureMaximumSeconds }

private fun Double.ms(): Long = (this * 1000.0).roundToLong()

private fun strictLyricText(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}

private fun lyricJson(source: String): JSONObject? {
    if (source.length > ObscureSourceLimit) return null
    val json = source.removePrefix("\uFEFF").trim()
    if (!json.startsWith('{') || !json.endsWith('}')) return null
    // Android org.json uses recursive descent. Bound nesting before creating the object graph.
    var depth = 0
    var quoted = false
    var escape = false
    for (ch in json) {
        if (quoted) {
            if (escape) escape = false
            else if (ch == '\\') escape = true
            else if (ch == '"') quoted = false
        } else when (ch) {
            '"' -> quoted = true
            '{', '[' -> if (++depth > 32) return null
            '}', ']' -> if (--depth < 0) return null
            '\'', '/', '#' -> return null // reject extensions Android's lenient tokenizer accepts
        }
    }
    if (quoted || depth != 0) return null
    return try { JSONObject(json) } catch (_: JSONException) { null }
}
