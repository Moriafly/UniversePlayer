package com.moriafly.universeplayer.lyrics

import android.util.Xml
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import org.xmlpull.v1.XmlPullParser

// HRC: HappyPlayer's haplayer.lrc(...) records, with one duration group per occurrence.
private val hrcCall = Regex("""^haplayer\.lrc\s*\(""", RegexOption.IGNORE_CASE)
private val hrcRange = Regex("""<(\d{1,10}),(\d{1,10})>""")
private val hrcDurationSet = Regex("""<([\d, \t]+)>""")
private val hrcUnit = Regex("""<([^<>]*)>""")
private val hrcOffset = Regex("""(?im)^[ \t]*(?:haplayer\.tag)?\[offset:[ \t]*([+-]?\d+)][ \t]*;?[ \t]*$""")

// KSC: KBuilder karaoke.add records; other Pascal-like statements are never executed.
private val kscCall = Regex("""^karaoke\.add\s*\(""", RegexOption.IGNORE_CASE)
private val kscClock = Regex("""(\d{1,4}):(\d{1,2})\.(\d{1,3})""")

// TRC: TTPod lines interleave explicit segment durations with their text.
private val trcDuration = Regex("""<(\d{1,10})>""")
private val wsyRoot = Regex("""(?is)^\s*(?:<\?xml\s+[^?]*\?>\s*)?<wsy(?:\s|>)""")

internal fun detectKaraokeLyrics(source: String): LyricsFormat? {
    if (wsyRoot.containsMatchIn(source)) return LyricsFormat.WSY
    for (raw in source.lineSequence()) {
        val line = raw.trim()
        if (hrcCall.containsMatchIn(line)) return LyricsFormat.HRC
        if (kscCall.containsMatchIn(line)) return LyricsFormat.KSC
        val stamp = lrcLineTimings(line).lastOrNull() ?: continue
        val bodyOffset = (stamp.range.last + 1 until line.length).firstOrNull { !line[it].isWhitespace() }
        if (bodyOffset != null && trcDuration.matchAt(line, bodyOffset) != null) {
            return LyricsFormat.TRC
        }
    }
    return null
}

internal fun readKaraokeLyrics(source: String, format: LyricsFormat): List<LyricLine> = when (format) {
    LyricsFormat.HRC -> readHrc(source)
    LyricsFormat.KSC -> readKsc(source)
    LyricsFormat.TRC -> readTrc(source)
    LyricsFormat.WSY -> runCatching { readWsy(source) }.getOrDefault(emptyList())
    else -> emptyList()
}.sortedWith(compareBy { it.timeMillis })

/** Decodes a native HappyPlayer .hrc container, not arbitrary compressed text. */
fun readHrcFile(bytes: ByteArray): String? {
    val maxSize = 1024 * 1024
    if (bytes.size !in 6..maxSize) return null
    val cmf = bytes[0].toInt() and 255
    val flg = bytes[1].toInt() and 255
    if ((cmf and 15) != 8 || (cmf ushr 4) > 7 || ((cmf shl 8) + flg) % 31 != 0 ||
        (flg and 32) != 0
    ) return null
    val inflater = Inflater()
    val output = ByteArrayOutputStream()
    try {
        inflater.setInput(bytes)
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            if (n == 0) {
                if (inflater.finished()) break
                return null
            }
            if (n > maxSize - output.size()) return null
            output.write(buffer, 0, n)
        }
        if (inflater.remaining != 0) return null
    } catch (_: DataFormatException) {
        return null
    } finally {
        inflater.end()
    }
    val source = runCatching { output.toByteArray().decodeToString(throwOnInvalidSequence = true) }.getOrNull()
        ?.removePrefix("\uFEFF") ?: return null
    return source.takeIf { '\u0000' !in it && detectKaraokeLyrics(it) == LyricsFormat.HRC &&
        readHrc(it).isNotEmpty() }
}

private fun readHrc(source: String): List<LyricLine> = buildList {
    // HRC's positive offset means play earlier (unlike this player's LRC offset convention).
    val offset = hrcOffset.find(source)?.groupValues?.get(1)?.toLongOrNull()?.coerceIn(-86_400_000, 86_400_000) ?: 0
    for (line in source.lineSequence()) {
        val fields = readCallFields(line.trim(), hrcCall, 3) ?: continue
        val units = hrcUnit.findAll(fields[1]).toList().takeIf { it.isNotEmpty() &&
            it.joinToString("") { m -> m.value } == fields[1] }?.map { it.groupValues[1] } ?: continue
        val ranges = hrcRange.findAll(fields[0]).toList()
        val groups = hrcDurationSet.findAll(fields[2]).toList()
        for ((index, range) in ranges.withIndex()) {
            val start = range.groupValues[1].toLong() - offset
            val end = range.groupValues[2].toLong() - offset
            val durationField = groups.getOrNull(index)?.groupValues?.get(1)
            val durations = durationField?.let(::durations).orEmpty()
            val lyric = buildDurationLine(start, end, units, durations)
            if (lyric != null) add(lyric)
        }
    }
}

private fun readKsc(source: String): List<LyricLine> = buildList {
    for (line in source.lineSequence()) {
        val fields = readCallFields(line.trim(), kscCall, 4) ?: continue
        val start = parseKscClock(fields[0]) ?: continue
        val end = parseKscClock(fields[1]) ?: continue
        val units = kscUnits(fields[2])
        val durations = durations(fields[3])
        buildDurationLine(start, end, units, durations)?.let(::add)
    }
}

private fun parseKscClock(input: String): Long? {
    val match = kscClock.matchEntire(input.trim()) ?: return null
    val seconds = match.groupValues[2].toInt().takeIf { it < 60 } ?: return null
    return match.groupValues[1].toLong() * 60_000 + seconds * 1000 + match.groupValues[3].padEnd(3, '0').toInt()
}

private fun kscUnits(text: String): List<String> = buildList {
    var index = 0
    while (index < text.length) {
        if (text[index] == '[') {
            val end = text.indexOf(']', index + 1)
            if (end > index + 1) {
                add(text.substring(index + 1, end))
                index = end + 1
                continue
            }
        }
        val count = Character.charCount(text.codePointAt(index))
        add(text.substring(index, index + count))
        index += count
    }
}

private fun readTrc(source: String): List<LyricLine> = buildList {
    val offset = lrcOffset(source)
    for (line in source.lineSequence()) {
        val stamps = lrcLineTimings(line)
        val last = stamps.lastOrNull() ?: continue
        val body = line.substring(last.range.last + 1).trimStart()
        val markers = trcDuration.findAll(body).toList()
        if (markers.firstOrNull()?.range?.first != 0) continue
        val units = markers.mapIndexed { i, marker ->
            body.substring(marker.range.last + 1, markers.getOrNull(i + 1)?.range?.first ?: body.length)
        }
        val lengths = markers.map { it.groupValues[1].toLong() }
        for (stamp in stamps) {
            val start = (lrcTime(stamp.groupValues[1]) ?: continue) + offset
            buildDurationLine(start, start + lengths.sum(), units, lengths)?.let(::add)
        }
    }
}

private fun durations(text: String): List<Long> = buildList {
    for (token in text.splitToSequence(',')) {
        val value = token.trim().toLongOrNull()?.takeIf { it in 0..9_999_999_999 } ?: return emptyList()
        add(value)
    }
}

private fun buildDurationLine(start: Long, end: Long, units: List<String>, lengths: List<Long>): LyricLine? {
    if (end <= maxOf(start, 0L)) return null
    val text = units.joinToString("")
    if (text.isBlank()) return null
    var from = start
    var index = 0
    val words = if (units.size != lengths.size) emptyList() else buildList {
        for ((unit, duration) in units.zip(lengths)) {
            val until = minOf(end, from + duration)
            val clippedStart = maxOf(from, 0)
            if (unit.isNotBlank() && until > clippedStart) {
                add(LyricWord(clippedStart, index, index + unit.length, until))
            }
            from = until
            index += unit.length
        }
    }
    return LyricLine(maxOf(start, 0), text, words, endMillis = end)
}

/** Parses quoted fields without interpreting the surrounding script. */
private fun readCallFields(line: String, command: Regex, count: Int): List<String>? {
    var index = (command.find(line) ?: return null).range.last + 1
    fun nextNonSpace(): Char? {
        while (line.getOrNull(index)?.isWhitespace() == true) index++
        return line.getOrNull(index)
    }
    val result = ArrayList<String>(count)
    repeat(count) { argument ->
        val quote = nextNonSpace()?.takeIf { it == '\'' || it == '"' } ?: return null
        index++
        val field = StringBuilder()
        val separator = if (argument == count - 1) ')' else ','
        while (true) {
            val c = line.getOrNull(index++) ?: return null
            if (c == quote) {
                if (line.getOrNull(index) == quote) {
                    index++
                } else {
                    val afterQuote = index
                    if (nextNonSpace() == separator) break
                    // HappyPlayer can write apostrophes in lyric text without escaping them.
                    index = afterQuote
                }
            }
            field.append(c)
        }
        result.add(field.toString())
        index++
    }
    val rest = line.substring(index).trim().removePrefix(";").trimStart()
    return result.takeIf { rest.isEmpty() || rest.startsWith("//") }
}

private data class WsyWord(val text: String?, val start: Long?, val end: Long?)

private fun readWsy(source: String): List<LyricLine> = buildList {
    if (source.contains("<!DOCTYPE", ignoreCase = true)) return@buildList
    val parser = Xml.newPullParser().apply { setInput(StringReader(source)) }
    if (parser.nextTag() != XmlPullParser.START_TAG || !parser.name.equals("wsy", ignoreCase = true)) return@buildList
    val rootDepth = parser.depth
    while (true) {
        when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> return@buildList
            XmlPullParser.END_TAG -> if (parser.depth == rootDepth) return@buildList
            XmlPullParser.START_TAG -> if (parser.name.equals("line", ignoreCase = true)) {
                readWsyLine(parser)?.let(::add)
            }
        }
    }
}

private fun readWsyLine(parser: XmlPullParser): LyricLine? {
    val depth = parser.depth
    var text: String? = null
    var start: Long? = null
    var end: Long? = null
    val units = mutableListOf<WsyWord>()
    loop@ while (true) {
        when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> return null
            XmlPullParser.END_TAG -> if (parser.depth == depth) break@loop
            XmlPullParser.START_TAG -> if (parser.depth == depth + 1) {
                when (parser.name.lowercase()) {
                    "linestring" -> text = parser.nextText()
                    "starttime" -> start = wsyTime(parser.nextText())
                    "endtime" -> end = wsyTime(parser.nextText())
                    "word" -> units += readWsyWord(parser)
                }
            }
        }
    }
    val display = text?.takeUnless(String::isBlank) ?: return null
    val lineStart = start ?: units.mapNotNull { it.start }.minOrNull() ?: return null
    val lineEnd = (end ?: units.mapNotNull { it.end }.maxOrNull())?.takeIf { it > lineStart }
    var cursor = 0
    var previousStart = lineStart
    val words = mutableListOf<LyricWord>()
    for (unit in units) {
        val content = unit.text ?: return LyricLine(lineStart, display, endMillis = lineEnd)
        val from = unit.start ?: return LyricLine(lineStart, display, endMillis = lineEnd)
        val until = unit.end ?: return LyricLine(lineStart, display, endMillis = lineEnd)
        // A provider may omit whitespace-only units when serializing line text.
        if (!display.startsWith(content, cursor)) {
            while (display.getOrNull(cursor)?.isWhitespace() == true) cursor++
        }
        if (!display.startsWith(content, cursor) || from < previousStart || until <= from ||
            (lineEnd != null && until > lineEnd)
        ) return LyricLine(lineStart, display, endMillis = lineEnd)
        if (content.isNotBlank()) words += LyricWord(from, cursor, cursor + content.length, until)
        cursor += content.length
        previousStart = from
    }
    return LyricLine(lineStart, display, words.takeIf { display.substring(cursor).isBlank() }.orEmpty(), endMillis = lineEnd)
}

private fun readWsyWord(parser: XmlPullParser): WsyWord {
    val depth = parser.depth
    var text: String? = null
    var start: Long? = null
    var end: Long? = null
    while (true) {
        when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.END_TAG -> if (parser.depth == depth) break
            XmlPullParser.START_TAG -> if (parser.depth == depth + 1) {
                when (parser.name.lowercase()) {
                    "wordstring" -> text = parser.nextText()
                    "starttime" -> start = wsyTime(parser.nextText())
                    "endtime" -> end = wsyTime(parser.nextText())
                }
            }
        }
    }
    return WsyWord(text, start, end)
}

private fun wsyTime(value: String): Long? =
    value.trim().toLongOrNull()?.takeIf { it in 0..9_999_999_999 }
