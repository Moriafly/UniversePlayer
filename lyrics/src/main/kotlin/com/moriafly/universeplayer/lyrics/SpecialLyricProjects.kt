package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

private const val SPECIAL_MAX_BYTES = 1_048_576
private const val SPECIAL_MAX_LINES = 5000

internal fun decodeSpecialLyricProject(
    bytes: ByteArray,
    source: String?,
    extension: String,
): String? {
    if (bytes.size !in 1..SPECIAL_MAX_BYTES) return null
    return try {
        when (extension.lowercase()) {
            "vl" -> karaokeImportSource(readVividLyrics(bytes))
            "qsch" -> readQspiceLyrics(bytes)
            "rlf" -> karaokeImportSource(readRhythmicaLyrics(bytes))
            "sxf" -> (source ?: bytes.toString(Charset.forName("windows-31j"))).let(::readSxfDrawingLyrics)
            else -> null
        }?.takeIf { it.length <= SPECIAL_MAX_BYTES && it.isNotBlank() && '\u0000' !in it }
    } catch (_: CharacterCodingException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal fun badLyricProject(): Nothing = throw IllegalArgumentException("Malformed lyric project")

internal fun ByteArray.projectU16(at: Int): Int =
    (this[at].toInt() and 255) or ((this[at + 1].toInt() and 255) shl 8)

internal fun ByteArray.projectU32(at: Int): Long =
    projectU16(at).toLong() or (projectU16(at + 2).toLong() shl 16)

internal fun ByteArray.projectMatch(at: Int, ascii: String): Boolean =
    ascii.length <= size - at && ascii.indices.all { this[at + it].toInt() == ascii[it].code }

private data class VividMark(val index: Int, val start: Int, val end: Int, val at: Long, val until: Long?)

// VividLyrics Editor VL2 mixed TEXT/SYNC binary; FoFLC source is the public interoperability reference:
// https://github.com/raynebc/editor-on-fire/blob/master/src/foflc/VL_parse.c
private fun readVividLyrics(bytes: ByteArray): List<LyricLine> {
    if (bytes.size < 40 || !bytes.projectMatch(0, "VL2\u0000") || !bytes.projectMatch(8, "TEXT") ||
        bytes.projectU32(4) != bytes.size - 8L
    ) return emptyList()
    val textSize = bytes.projectU32(12).takeIf { it in 16..bytes.size - 24L && it % 4 == 0L }?.toInt()
        ?: return emptyList()
    val sync = 16 + textSize
    if (!bytes.projectMatch(sync, "SYNC")) return emptyList()
    val syncSize = bytes.projectU32(sync + 4)
    if (syncSize != bytes.size - sync - 8L || syncSize % 16L != 0L) return emptyList()
    var cursor = 16
    fun readUtf16(): String {
        val start = cursor
        while (cursor < sync && bytes.projectU16(cursor) != 0) cursor += 2
        if (cursor >= sync) badLyricProject()
        val text = Charsets.UTF_16LE.newDecoder().decode(ByteBuffer.wrap(bytes, start, cursor - start)).toString()
        cursor += 2
        return text
    }
    repeat(4) { readUtf16() } // title, artist, album, editor
    val delay = readUtf16().trim().takeIf(String::isNotEmpty)?.toLongOrNull() ?: 0L
    if (delay !in -86_400_000L..86_400_000L) return emptyList()
    repeat(3) { if (readUtf16().isNotEmpty()) badLyricProject() }
    val text = mutableListOf<String>()
    while (cursor < sync) {
        if (text.size >= SPECIAL_MAX_LINES) badLyricProject()
        text += readUtf16()
    }
    // The table stores the line index, 16-bit code-unit positions and hundredths-of-second timestamps.
    val marks = mutableMapOf<Int, MutableList<VividMark>>()
    for (entry in sync + 8 until bytes.size step 16) {
        val line = bytes.projectU16(entry)
        val start = bytes.projectU16(entry + 4)
        val end = bytes.projectU16(entry + 6)
        val time = bytes.projectU32(entry + 8)
        val endTime = bytes.projectU32(entry + 12)
        if (line == 65535 || start == 65535 || time == 0xffff_ffffL) continue
        val value = text.getOrNull(line) ?: badLyricProject()
        if (start >= value.length || end != 65535 && (end < start || end > value.length)) badLyricProject()
        val begin = (time * 10 - delay).coerceAtLeast(0)
        val until = if (endTime == 0xffff_ffffL) null else (endTime * 10 - delay).takeIf { it > begin }
        marks.getOrPut(line) { mutableListOf() } += VividMark(line, start, end, begin, until)
    }
    return text.mapIndexedNotNull { index, value ->
        if (value.isBlank()) return@mapIndexedNotNull null
        val lineMarks = marks[index].orEmpty().sortedBy(VividMark::start)
        val words = lineMarks.mapIndexedNotNull { i, item ->
            val next = lineMarks.getOrNull(i + 1)?.start ?: value.length
            // FoFLC's writer uses inclusive ends; some readers use an exclusive boundary.
            // Never cross into the following syllable, and retain the whole native line text.
            val end = if (item.end == 65535) value.length else minOf(item.end + 1, next, value.length)
            if (end <= item.start || value[item.start].isLowSurrogate() ||
                (end < value.length && value[end].isLowSurrogate())
            ) null else LyricWord(item.at, item.start, end, item.until)
        }
        LyricLine(
            lineMarks.minOfOrNull(VividMark::at) ?: -1,
            value,
            words,
            endMillis = lineMarks.maxOfOrNull { it.until ?: it.at }?.takeIf {
                it > (lineMarks.minOfOrNull(VividMark::at) ?: 0)
            },
        )
    }
}

private val qschTextRecord =
    Regex("""^text\s+\(\s*-?\d+\s*,\s*-?\d+\s*\)\s+\d+\s+-?\d+\s+([01])\s+(?:0x[0-9A-Fa-f]+|-?\d+)\s+-?\d+\s+-?\d+\s+"([\s\S]*)"\s*$""")

// QSCH data begins with four marker bytes then encoded «schematic ...» records.
// Qorvo uses this file in PyQSPICE; format details are corroborated by spicelib QschEditor.
// https://github.com/nunobrum/spicelib/blob/main/spicelib/editor/qsch_editor.py
private fun readQspiceLyrics(bytes: ByteArray): String? {
    if (bytes.size < 16 || bytes[0].toInt() and 255 != 255 || bytes[1].toInt() and 255 != 216 ||
        bytes[2].toInt() and 255 != 255 || bytes[3].toInt() and 255 != 219
    ) return null
    val source = bytes.copyOfRange(4, bytes.size).toString(Charset.forName("windows-1252"))
    if (!source.trimStart().startsWith("«schematic")) return null
    val lines = mutableListOf<String>()
    var nested = 0
    var quote = false
    var record = 0
    var rootClosed = false
    source.forEachIndexed { index, char ->
        if (rootClosed && !char.isWhitespace()) return null
        if (char == '"' && nested > 0) quote = !quote
        if (!quote) when (char) {
            '«' -> {
                if (++nested > 64) return null
                if (nested == 2) record = index + 1
            }
            '»' -> {
                if (nested <= 0) return null
                if (nested == 2 && source.regionMatches(record, "text ", 0, 5)) {
                    if (index - record > 32768) return null
                    val match = qschTextRecord.matchEntire(source.substring(record, index)) ?: return null
                    val comment = match.groupValues[1] == "1"
                    val raw = match.groupValues[2]
                    val commandFlag = raw.startsWith("ï»¿")
                    val label = raw.removePrefix("ï»¿").replace("\\n", "\n").trim()
                    if ((!commandFlag || comment) && !label.startsWith('.') && label.isNotBlank()) {
                        if (lines.size >= SPECIAL_MAX_LINES) return null
                        lines += label
                    }
                }
                if (--nested == 0) rootClosed = true
            }
        }
    }
    if (quote || nested != 0 || !rootClosed) return null
    return lines.joinToString("\n").takeIf(String::isNotBlank)
}
