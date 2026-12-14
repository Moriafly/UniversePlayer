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
    QTTEXT("qttext", "text/plain"),
    VSF("vsf", "text/plain"),
    S2K("s2k", "text/plain"),
    SSTS("ssts", "text/plain"),
    STREAM_SST("sst", "text/plain"),
    JSON3("json3", "application/json"),
    SRV1("srv1", "application/xml"),
    SRV2("srv2", "application/xml"),
    SRV3("srv3", "application/xml"),
    SBV("sbv", "text/plain"),
    AQT("aqt", "text/plain"),
    DKS("dks", "text/plain"),
    JSS("jss", "text/plain"),
    MPL2("mpl2", "text/plain"),
    MPSUB("mpsub", "text/plain"),
    PJS("pjs", "text/plain"),
    MICRODVD("sub", "text/plain"),
    SUBVIEWER("sub", "text/plain"),
    SBT("sbt", "text/plain"),
    SST("sst", "text/plain"),
    VKT("vkt", "text/plain"),
    ZEG("zeg", "text/plain"),
    CMML("cmml", "application/xml"),
    REALTEXT("rt", "application/xml"),
    SAMI("sami", "text/plain"),
    SMIL("smil", "application/xml"),
    SMILTEXT("smiltext", "application/xml"),
    TEXML("texml", "application/xml"),
    TTXT("ttxt", "application/xml"),
    USF("usf", "application/xml"),
    SCC("scc", "text/plain"),
    TTS("tts", "text/plain"),
    MCC("mcc", "text/plain"),
    ZRCE("zrce", "application/octet-stream"),
    STL("stl", "text/plain"),
    CHART("chart", "text/plain"),
    ULTRASTAR("ultrastar", "text/plain"),
    ;

    val supportsLrcSynchronization: Boolean get() = this == TEXT || this == LRC
}

// The editor, drafts and playback all persist the source alone. Keep a format
// hint only where discarding the file name would change the interpretation.
private val importHeaders = mapOf(
    "[upformat:lrc]\n" to LyricsFormat.LRC,
    "[upformat:spl]\n" to LyricsFormat.SPL,
    "[upformat:dks]\n" to LyricsFormat.DKS,
)

internal fun retainLyricFormat(text: String, extension: String?): String {
    val expected = when (extension) {
        "dks" -> LyricsFormat.DKS
        "spl", "eslrc" -> LyricsFormat.SPL
        "lrc", "lrcutf8", "elrc", "rlrc", "tlrc" -> LyricsFormat.LRC
        else -> return text
    }
    val detected = lyricsFormat(text)
    if (detected == expected) return text
    val ambiguous = when (expected) {
        LyricsFormat.DKS -> detected == LyricsFormat.LRC && readLegacySubtitleLyrics(text, expected).isNotEmpty()
        LyricsFormat.SPL -> detected == LyricsFormat.LRC && readSpl(text).any { it.timeMillis >= 0 }
        LyricsFormat.LRC -> detected == LyricsFormat.DKS
        else -> false
    }
    return if (ambiguous) importHeaders.entries.first { it.value == expected }.key + text else text
}

fun exportedLyricSource(source: String): String =
    importHeaders.keys.firstOrNull { source.startsWith(it) }?.let { source.removePrefix(it) } ?: source

fun lyricsFormat(source: String): LyricsFormat {
    val text = source.removePrefix("\uFEFF")
    for ((header, format) in importHeaders) if (text.startsWith(header)) return format
    if (ttmlRoot.containsMatchIn(text)) return LyricsFormat.TTML
    detectSubtitleFormat(text)?.let { return it }
    if (detectZrce(text)) return LyricsFormat.ZRCE
    if (isQuickTimeText(text)) return LyricsFormat.QTTEXT
    detectStructuredLyrics(text)?.let { return it }
    detectExtendedLrc(text)?.let { return it }
    detectYouTubeSubtitleLyrics(text)?.let { return it }
    detectMarkupSubtitleLyrics(text)?.let { return it }
    detectWorkshopSubtitles(text)?.let { return it }
    detectBroadcastSubtitleLyrics(text)?.let { return it }
    detectRhythmLyrics(text)?.let { return it }
    detectLegacySubtitleLyrics(text)?.let { return it }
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
        LyricsFormat.CHART, LyricsFormat.ULTRASTAR -> readRhythmLyrics(text, format)
        LyricsFormat.JSON3, LyricsFormat.SRV1, LyricsFormat.SRV2, LyricsFormat.SRV3, LyricsFormat.SBV -> readYouTubeSubtitleLyrics(text, format)
        LyricsFormat.AQT, LyricsFormat.DKS, LyricsFormat.JSS, LyricsFormat.MPL2, LyricsFormat.MPSUB,
        LyricsFormat.PJS, LyricsFormat.MICRODVD, LyricsFormat.SUBVIEWER, LyricsFormat.SBT, LyricsFormat.SST,
        LyricsFormat.VKT, LyricsFormat.ZEG -> readLegacySubtitleLyrics(text, format)
        LyricsFormat.CMML, LyricsFormat.REALTEXT, LyricsFormat.SAMI, LyricsFormat.SMIL, LyricsFormat.SMILTEXT,
        LyricsFormat.TEXML, LyricsFormat.TTXT, LyricsFormat.USF -> readMarkupSubtitleLyrics(text, format)
        LyricsFormat.SCC, LyricsFormat.TTS, LyricsFormat.STL, LyricsFormat.MCC -> readBroadcastSubtitleLyrics(text, format)
        LyricsFormat.TTML -> runCatching { readTtml(text) }.getOrDefault(emptyList()).sortedBy(LyricLine::timeMillis)
        LyricsFormat.SPL -> readSpl(text)
        LyricsFormat.QTTEXT -> readQuickTimeText(text)
        LyricsFormat.ZRCE -> readZrce(text)
        LyricsFormat.VSF, LyricsFormat.S2K, LyricsFormat.SSTS, LyricsFormat.STREAM_SST -> readWorkshopSubtitles(text, format)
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

private fun readTtml(source: String): List<LyricLine> {
    if (source.contains("<!DOCTYPE", ignoreCase = true)) return emptyList()
    val parser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(source.reader())
    }
    val lines = mutableListOf<Pair<String?, LyricLine>>()
    val supplements = mutableMapOf<String, MutableList<LyricCompanion>>()
    var container: LyricCompanionKind? = null
    var containerDepth = -1
    var timing = TtmlTiming()
    while (true) {
        when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.END_TAG -> if (parser.depth == containerDepth) {
                container = null
                containerDepth = -1
            }
            XmlPullParser.START_TAG -> when (parser.name) {
                "tt" -> if (parser.depth == 1) {
                    timing = TtmlTiming(
                        parser.attribute("frameRate"), parser.attribute("frameRateMultiplier"),
                        parser.attribute("subFrameRate"), parser.attribute("tickRate"),
                        parser.attribute("timeBase"), parser.attribute("dropMode"),
                    )
                }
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
                        val text = parser.readLyricText(timing).main.text.toString().trim()
                        if (text.isNotEmpty()) supplements.getOrPut(key, ::mutableListOf).add(LyricCompanion(kind, text))
                    }
                }
                "p" -> {
                    val rawBegin = parser.attribute("begin")
                    val start = rawBegin?.let(timing::parse) ?: -1
                    val end = parser.timedEnd(timing, start.takeIf { it >= 0 })
                    val key = parser.attribute("key")
                    val body = parser.readLyricText(timing)
                    if (rawBegin != null && start < 0) continue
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

private fun XmlPullParser.timedEnd(timing: TtmlTiming, start: Long?): Long? {
    val explicit = attribute("end")?.let(timing::parse)
    val durationEnd = attribute("dur")?.let(timing::parse)?.let { duration ->
        start?.takeIf { duration <= Long.MAX_VALUE - it }?.plus(duration)
    }
    return listOfNotNull(explicit, durationEnd).minOrNull()?.takeIf { start == null || it > start }
}

private fun XmlPullParser.readLyricText(timing: TtmlTiming): TtmlLyricText {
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
                val begin = attribute("begin")?.let(timing::parse) ?: parent.begin
                stack.add(TtmlFrame(target, begin, timedEnd(timing, begin) ?: parent.end, role))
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
