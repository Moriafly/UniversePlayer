package com.moriafly.universeplayer.lyrics

import android.util.Xml
import org.xmlpull.v1.XmlPullParser

private val lineTiming = Regex("""\[(\d+:\d{1,2}(?:[.:]\d{1,3})?)\]""")
internal val lrcWordTiming = Regex("""<(\d+:\d{1,2}(?:[.:]\d{1,3})?)>""")
private val offsetTag = Regex("""(?im)^\[offset:\s*([+-]?\d+)\]""")
internal val lrcHeader = Regex("""^\[[a-zA-Z]+:.*]$""")

private val ttmlRoot = Regex("""(?is)^\s*(?:<\?xml.*?\?>\s*)?<(?:[\w.-]+:)?tt(?:\s|>)""")

enum class LyricsFormat(val extension: String, val mimeType: String) {
    TEXT("txt", "text/plain"),
    LRC("lrc", "application/octet-stream"),
    TTML("ttml", "application/ttml+xml"),
    SPL("spl", "application/octet-stream"),
    SRT("srt", "application/x-subrip"),
    WEBVTT("vtt", "text/vtt"),
    ASS("ass", "text/x-ssa"),
    SSA("ssa", "text/x-ssa"),
    ALRC("alrc", "application/octet-stream"),
    LRCV2("lrcv2", "application/octet-stream"),
    LRCX("lrcx", "application/octet-stream"),
    KRC("krc", "application/octet-stream"),
    YRC("yrc", "application/octet-stream"),
    QRC("qrc", "application/octet-stream"),
    MRC("mrc", "application/octet-stream"),
    HRC("hrc", "application/octet-stream"),
    KSC("ksc", "application/octet-stream"),
    TRC("trc", "application/octet-stream"),
    WSY("wsy", "application/xml"),
    LYRICSFILE("lyricsfile.yaml", "application/yaml"),
    LDDC("lddc", "application/json"),
    LYL("lyl", "application/octet-stream"),
    LYS("lys", "application/octet-stream"),
    LQE("lqe", "application/octet-stream"),
    ;

    val supportsLrcSynchronization: Boolean get() = this == TEXT || this == LRC
}

fun lyricsFormat(source: String): LyricsFormat {
    val text = source.removePrefix("\uFEFF")
    if (ttmlRoot.containsMatchIn(text)) return LyricsFormat.TTML
    detectSubtitleFormat(text)?.let { return it }
    detectStructuredLyrics(text)?.let { return it }
    detectExtendedLrc(text)?.let { return it }
    detectPlatformLyrics(text)?.let { return it }
    detectKaraokeLyrics(text)?.let { return it }
    if (looksLikeSpl(text)) return LyricsFormat.SPL
    return if (text.lineSequence().any { line -> lrcLineTimings(line).any { lrcTime(it.groupValues[1]) != null } }) {
        LyricsFormat.LRC
    } else {
        LyricsFormat.TEXT
    }
}

internal fun lrcLineTimings(line: String): List<MatchResult> = buildList {
    var start = line.indexOfFirst { !it.isWhitespace() }
    while (start >= 0 && start < line.length) {
        val marker = lineTiming.matchAt(line, start) ?: break
        add(marker)
        start = marker.range.last + 1
        while (start < line.length && line[start].isWhitespace()) start++
    }
}

internal fun lrcOffset(source: String): Long =
    offsetTag.find(source)?.groupValues?.get(1)?.toLongOrNull()?.coerceIn(-86_400_000, 86_400_000) ?: 0

fun canSaveLyrics(source: String): Boolean =
    source.isNotBlank() && '\u0000' !in source && parseLyrics(source).any { it.text.isNotBlank() }

fun parseLyrics(source: String): List<LyricLine> {
    val text = source.removePrefix("\uFEFF")
    if (text.isBlank()) return emptyList()
    return when (val format = lyricsFormat(text)) {
        LyricsFormat.TEXT, LyricsFormat.LRC -> readLrc(text)
        LyricsFormat.TTML -> runCatching { readTtml(text) }.getOrDefault(emptyList()).sortedBy(LyricLine::timeMillis)
        LyricsFormat.SPL -> readSpl(text)
        LyricsFormat.ASS, LyricsFormat.SSA, LyricsFormat.SRT, LyricsFormat.WEBVTT -> readSubtitles(text, format)
        LyricsFormat.ALRC, LyricsFormat.LRCV2, LyricsFormat.LRCX -> readExtendedLrc(text, format)
        LyricsFormat.KRC, LyricsFormat.YRC, LyricsFormat.QRC, LyricsFormat.MRC -> readPlatformLyrics(text, format)
        LyricsFormat.HRC, LyricsFormat.KSC, LyricsFormat.TRC, LyricsFormat.WSY -> readKaraokeLyrics(text, format)
        LyricsFormat.LYRICSFILE, LyricsFormat.LDDC, LyricsFormat.LYL, LyricsFormat.LYS, LyricsFormat.LQE ->
            readStructuredLyrics(text, format)
    }
}

private fun readLrc(source: String): List<LyricLine> {
    val offset = lrcOffset(source)
    val timed = mutableListOf<LyricLine>()
    val untimed = mutableListOf<LyricLine>()
    val preceding = mutableMapOf<Long, MutableList<LyricLine>>()
    for (rawLine in source.lineSequence()) {
        val timing = lrcLineTimings(rawLine)
        val timestamps = timing.mapNotNull { lrcTime(it.groupValues[1]) }
        if (timestamps.isEmpty()) {
            val text = rawLine.trim()
            if (text.isNotBlank() && !lrcHeader.matches(text)) untimed.add(LyricLine(-1, text))
            continue
        }
        val body = rawLine.substring(timing.last().range.last + 1).trim()
        val markers = lrcWordTiming.findAll(body).toList()
        val words = mutableListOf<LyricWord>()
        val text = if (markers.isEmpty()) body else buildString {
            var nextOffset = 0
            markers.forEachIndexed { index, marker ->
                append(body.substring(nextOffset, marker.range.first))
                nextOffset = markers.getOrNull(index + 1)?.range?.first ?: body.length
                val start = length
                append(body.substring(marker.range.last + 1, nextOffset))
                lrcTime(marker.groupValues[1])?.let { time ->
                    if (start != length) words.add(LyricWord((time + offset).coerceAtLeast(0), start, length))
                }
            }
        }
        if (untimed.isNotEmpty()) {
            val firstTime = (timestamps.min() + offset).coerceAtLeast(0)
            preceding.getOrPut(firstTime, ::mutableListOf).addAll(untimed)
            untimed.clear()
        }
        timestamps.forEach { start ->
            val shift = start - timestamps.first()
            val adjusted = if (shift == 0L) words else words.map {
                it.copy(timeMillis = (it.timeMillis + shift).coerceAtLeast(0))
            }
            timed.add(LyricLine((start + offset).coerceAtLeast(0), text, adjusted))
        }
    }

    return buildList {
        for ((time, group) in timed.groupBy(LyricLine::timeMillis).toSortedMap()) {
            addAll(preceding[time].orEmpty())
            add(group.first().copy(companions = group.drop(1).filter { it.text.isNotBlank() }.map {
                LyricCompanion(LyricCompanionKind.TRANSLATION, it.text)
            }.distinct()))
        }
        addAll(untimed)
    }
}

internal fun lrcTime(value: String): Long? {
    val separator = value.indexOf(':')
    if (separator < 0) return null
    val minutes = value.substring(0, separator).toLongOrNull()?.takeIf { it in 0..1440 } ?: return null
    val rest = value.substring(separator + 1)
    val seconds = rest.substringBefore('.').substringBefore(':').toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    val fraction = rest.substringAfter('.', rest.substringAfter(':', ""))
    val millis = if (fraction.isEmpty()) 0 else fraction.padEnd(3, '0').toIntOrNull()?.takeIf { it in 0..999 } ?: return null
    return minutes * 60_000 + seconds * 1000 + millis
}

private fun timeMillis(text: String): Long? {
    val value = text.trim()
    if (value.endsWith("ms")) return value.dropLast(2).toDoubleOrNull()?.takeIf(Double::isFinite)?.toLong()
    if (value.endsWith('s')) return value.dropLast(1).toDoubleOrNull()?.takeIf(Double::isFinite)?.times(1000)?.toLong()
    if (':' !in value) {
        return value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.times(1000)?.toLong()
    }
    val parts = value.split(':')
    if (parts.size !in 2..3) return null
    val seconds = parts.last().toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..<60.0 } ?: return null
    val minutes = parts[parts.size - 2].toIntOrNull()?.takeIf { it in 0..1440 } ?: return null
    val hours = if (parts.size == 3) parts.first().toIntOrNull()?.takeIf { it in 0..24 } ?: return null else 0
    return hours * 3_600_000L + minutes * 60_000L + (seconds * 1000).toLong()
}

private fun readTtml(source: String): List<LyricLine> {
    val parser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(source.reader())
    }
    val lines = mutableListOf<Pair<String?, LyricLine>>()
    val supplements = mutableMapOf<String, MutableList<LyricCompanion>>()
    var container: LyricCompanionKind? = null
    var containerDepth = -1
    while (true) {
        when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.END_TAG -> if (parser.depth == containerDepth) {
                container = null
                containerDepth = -1
            }
            XmlPullParser.START_TAG -> when (parser.name) {
                "translation", "transliteration" -> {
                    container = if (parser.name == "translation") {
                        LyricCompanionKind.TRANSLATION
                    } else LyricCompanionKind.PRONUNCIATION
                    containerDepth = parser.depth
                }
                "text" -> {
                    val kind = container
                    val key = parser.attribute("for")
                    if (kind != null && key != null) {
                        val text = parser.readLyricText().main.text.toString().trim()
                        if (text.isNotEmpty()) supplements.getOrPut(key, ::mutableListOf).add(LyricCompanion(kind, text))
                    }
                }
                "p" -> {
                    val start = parser.attribute("begin")?.let(::timeMillis) ?: -1
                    val end = parser.attribute("end")?.let(::timeMillis)?.takeIf { it > start }
                    val key = parser.attribute("key")
                    val body = parser.readLyricText()
                    val raw = body.main.text.toString()
                    val text = raw.trim()
                    if (text.isNotEmpty()) {
                        val left = raw.indexOfFirst { !it.isWhitespace() }
                        val words = body.main.words.mapNotNull { word ->
                            val from = (word.start - left).coerceIn(0, text.length)
                            val to = (word.end - left).coerceIn(0, text.length)
                            if (from == to) null else word.copy(start = from, end = to)
                        }
                        lines.add(key to LyricLine(start, text, words, body.companions, end))
                    }
                }
            }
        }
    }
    return lines.map { (key, line) ->
        line.copy(companions = (line.companions + key?.let(supplements::get).orEmpty()).distinct())
    }
}

private fun XmlPullParser.attribute(localName: String): String? =
    (0 until attributeCount).firstOrNull { getAttributeName(it) == localName }?.let(::getAttributeValue)

private class TtmlText(
    val text: StringBuilder = StringBuilder(),
    val words: MutableList<LyricWord> = mutableListOf(),
)

private data class TtmlFrame(
    val text: TtmlText,
    val begin: Long?,
    val end: Long?,
    val companion: LyricCompanionKind?,
)

private data class TtmlLyricText(val main: TtmlText, val companions: List<LyricCompanion>)

private fun XmlPullParser.readLyricText(): TtmlLyricText {
    val main = TtmlText()
    val companions = mutableListOf<LyricCompanion>()
    val stack = ArrayDeque<TtmlFrame>()
    stack.add(TtmlFrame(main, null, null, null))
    while (stack.isNotEmpty()) {
        when (next()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.START_TAG -> {
                val parent = stack.last()
                val role = when (attribute("role")) {
                    "x-translation" -> LyricCompanionKind.TRANSLATION
                    "x-roman" -> LyricCompanionKind.PRONUNCIATION
                    "x-bg" -> LyricCompanionKind.BACKGROUND
                    else -> null
                }
                val target = if (role == null) parent.text else TtmlText()
                if (name == "br") target.text.append('\n')
                stack.add(TtmlFrame(
                    target,
                    attribute("begin")?.let(::timeMillis) ?: parent.begin,
                    attribute("end")?.let(::timeMillis) ?: parent.end,
                    role,
                ))
            }
            XmlPullParser.TEXT -> {
                val value = text.orEmpty()
                if (value.isBlank() && '\n' in value) continue
                val frame = stack.last()
                val start = frame.text.text.length
                frame.text.text.append(value)
                frame.begin?.let {
                    if (value.isNotEmpty()) frame.text.words.add(LyricWord(it, start, frame.text.text.length, frame.end))
                }
            }
            XmlPullParser.END_TAG -> {
                val frame = stack.removeLast()
                frame.companion?.let { kind ->
                    val text = frame.text.text.toString().trim()
                    if (text.isNotEmpty()) companions.add(LyricCompanion(kind, text))
                }
            }
        }
    }
    return TtmlLyricText(main, companions)
}
