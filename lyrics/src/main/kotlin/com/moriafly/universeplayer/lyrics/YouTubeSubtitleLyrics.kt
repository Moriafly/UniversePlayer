package com.moriafly.universeplayer.lyrics

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import kotlin.math.roundToLong

private const val maxCaptionTime = 604_800_000L // one week in milliseconds; also bounds arithmetic
private const val maxCaptionSource = 1_048_576
private val transcriptRoot = Regex("""^(?:<\?xml[^>]*>\s*)?<transcript(?=[\s>/])""")
private val timedTextRoot = Regex("""^(?:<\?xml[^>]*>\s*)?<timedtext(?=[\s>/])[^>]*>""")
private val srv3Root = Regex("""\sformat\s*=\s*(?:"3"|'3')""")
private val srv3Cue = Regex("""<p\s[^>]*\bt\s*=""")
private val dtd = Regex("""<!\s*(?:DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE)
private val json3Shape = Regex("""(?:^|[,\{])\s*"(?:wireMagic|events)"\s*:""")
private val sbvTime = """([0-9]{1,4}):([0-9]{2}):([0-9]{2})\.([0-9]{3})"""
private val sbvCue = Regex("""^${sbvTime}\s*,\s*${sbvTime}$""")
private val legacyHtmlEntity = Regex("""&(?:amp|lt|gt|quot|apos|nbsp|#[0-9]{1,7}|#x[0-9A-Fa-f]{1,6});""")

internal fun detectYouTubeSubtitleLyrics(source: String): LyricsFormat? {
    if (source.length > maxCaptionSource) return null
    val text = source.removePrefix("\uFEFF").trimStart()
    if (transcriptRoot.containsMatchIn(text)) return LyricsFormat.SRV1
    timedTextRoot.find(text)?.let { root ->
        return if (srv3Root.containsMatchIn(root.value) || srv3Cue.containsMatchIn(text)) {
            LyricsFormat.SRV3
        } else LyricsFormat.SRV2
    }
    if (text.startsWith('{') && json3Shape.containsMatchIn(text) && boundedCaptionJson(text)) {
        val root = runCatching { JSONObject(text) }.getOrNull()
        val events = root?.optJSONArray("events")
        if (events != null && (root.optString("wireMagic") == "pb3" || (0 until events.length()).any { i ->
                events.optJSONObject(i)?.let { it.has("tStartMs") && it.optJSONArray("segs") != null } == true
            })
        ) return LyricsFormat.JSON3
    }
    if (sbvCue.matches(text.lineSequence().firstOrNull().orEmpty().trim())) return LyricsFormat.SBV
    return null
}

internal fun readYouTubeSubtitleLyrics(source: String, format: LyricsFormat): List<LyricLine> {
    if (source.length > maxCaptionSource) return emptyList()
    val clean = source.removePrefix("\uFEFF")
    return when (format) {
        LyricsFormat.JSON3 -> readJson3(clean)
        LyricsFormat.SRV1, LyricsFormat.SRV2, LyricsFormat.SRV3 -> readYouTubeXml(clean, format)
        LyricsFormat.SBV -> readSbv(clean)
        else -> emptyList()
    }.sortedBy(LyricLine::timeMillis)
}

// org.json's parser recurses; check depth before giving it a local document.
private fun boundedCaptionJson(source: String): Boolean {
    if (source.length > maxCaptionSource) return false
    val text = source.trim()
    if (!text.startsWith('{') || !text.endsWith('}')) return false
    val openings = CharArray(32)
    var depth = 0
    var quoted = false
    var escaped = false
    for ((index, ch) in text.withIndex()) {
        if (quoted) {
            if (escaped) escaped = false
            else if (ch == '\\') escaped = true
            else if (ch == '"') quoted = false
        } else when (ch) {
            '"' -> quoted = true
            '{', '[' -> {
                if (depth == openings.size) return false
                openings[depth++] = ch
            }
            '}', ']' -> {
                if (depth == 0 || openings[--depth] != (if (ch == '}') '{' else '[')) return false
                if (depth == 0 && index != text.lastIndex) return false
            }
            // Reject JavaScript, JSON comments and org.json's nonstandard single-quoted strings.
            '/', '\'', '(', ')' -> return false
        }
    }
    return depth == 0 && !quoted
}

private data class CaptionPart(
    val text: String,
    val offset: Long? = null,
    val duration: Long? = null,
)

private fun millis(raw: String?): Long? =
    raw?.toLongOrNull()?.takeIf { it in 0..maxCaptionTime }

private fun captionEnd(start: Long, duration: Long?): Long? =
    duration?.takeIf { it > 0 && start + it <= maxCaptionTime }?.let { start + it }

private fun cueLine(start: Long, duration: Long?, parts: List<CaptionPart>): LyricLine? {
    val text = StringBuilder()
    val words = mutableListOf<LyricWord>()
    val lineEnd = captionEnd(start, duration)
    // Style-only segments must not manufacture lyric-level timing.
    val hasTiming = parts.any { it.offset?.let { t -> t > 0 } == true || it.duration != null }
    var lastStart = -1L
    for (part in parts) {
        val cleaned = part.text.replace("\u200b", "")
        val textStart = text.length
        text.append(cleaned)
        val offset = part.offset ?: if (lastStart == -1L) 0L else null
        if (hasTiming && offset != null && cleaned.isNotBlank() && offset >= lastStart &&
            start + offset <= maxCaptionTime && (lineEnd == null || start + offset < lineEnd)
        ) {
            val absolute = start + offset
            val end = captionEnd(absolute, part.duration)
            words += LyricWord(absolute, textStart, text.length, end)
            lastStart = offset
        }
    }
    if (text.isBlank()) return null
    val bounds = arrayOfNulls<LyricWord>(words.size)
    var following: Long? = null
    for (i in words.indices.reversed()) {
        val word = words[i]
        val end = listOfNotNull(word.endMillis, following, lineEnd).filter { it > word.timeMillis }.minOrNull()
        bounds[i] = word.copy(endMillis = end)
        following = word.timeMillis
    }
    return LyricLine(start, text.toString(), bounds.filterNotNull(), endMillis = lineEnd)
}

private fun readJson3(source: String): List<LyricLine> {
    if (!boundedCaptionJson(source)) return emptyList()
    val events = runCatching { JSONObject(source).optJSONArray("events") }.getOrNull() ?: return emptyList()
    return buildList {
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            val start = millis((event.opt("tStartMs") as? Number)?.toString()) ?: continue
            val duration = millis((event.opt("dDurationMs") as? Number)?.toString())
            val segs = event.optJSONArray("segs") ?: continue // window and gap events
            val parts = buildList {
                for (j in 0 until segs.length()) {
                    val seg = segs.optJSONObject(j) ?: continue
                    val text = seg.opt("utf8") as? String ?: continue
                    add(CaptionPart(text, millis((seg.opt("tOffsetMs") as? Number)?.toString())))
                }
            }
            cueLine(start, duration, parts)?.let(::add)
        }
    }
}

private fun readYouTubeXml(source: String, format: LyricsFormat): List<LyricLine> = runCatching {
    require(!dtd.containsMatchIn(source))
    val parser = Xml.newPullParser().apply {
        if (getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(StringReader(source))
    }
    val root = if (format == LyricsFormat.SRV1) "transcript" else "timedtext"
    val tag = if (format == LyricsFormat.SRV3) "p" else "text"
    var rootSeen = false
    var srv2Start: Long? = null
    var srv2End: Long? = null
    val srv2Parts = mutableListOf<CaptionPart>()
    buildList {
        fun flushSrv2() {
            val start = srv2Start ?: return
            val end = srv2End
            cueLine(start, end?.minus(start), srv2Parts)?.let(::add)
            srv2Start = null
            srv2End = null
            srv2Parts.clear()
        }
        while (true) when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.START_TAG -> {
                require(parser.depth <= 32)
                if (!rootSeen) {
                    require(parser.name == root)
                    rootSeen = true
                    continue
                }
                if (parser.name != tag) continue
                val start = if (format == LyricsFormat.SRV1) seconds(parser.getAttributeValue(null, "start"))
                    else millis(parser.getAttributeValue(null, "t"))
                val duration = if (format == LyricsFormat.SRV1) seconds(parser.getAttributeValue(null, "dur"))
                    else millis(parser.getAttributeValue(null, "d"))
                val append = parser.getAttributeValue(null, "append") == "1"
                val parts = readCaptionParts(parser, format)
                if (format == LyricsFormat.SRV2) {
                    if (!append) flushSrv2()
                    if (start == null) continue
                    val initial = if (append) srv2Start ?: continue else start
                    if (start < initial) continue
                    srv2Start = initial
                    val end = captionEnd(start, duration)
                    if (end != null) srv2End = maxOf(srv2End ?: end, end)
                    val text = parts.joinToString("") { it.text }
                    if (text.isNotBlank() || (srv2Parts.isNotEmpty() && text.contains('\n'))) {
                        val previous = srv2Parts.lastOrNull()?.text?.lastOrNull()
                        val first = text.firstOrNull()
                        val insertSpace = previous?.let { it.code < 128 && it.isLetterOrDigit() } == true &&
                            first?.let { it.code < 128 && it.isLetterOrDigit() } == true
                        val wordDuration = duration.takeIf { append || srv2Parts.isNotEmpty() }
                        // The base element often spans the whole caption, not just its first word.
                        srv2Parts += CaptionPart(if (insertSpace) " $text" else text, start - initial, wordDuration)
                    }
                } else if (start != null) {
                    cueLine(start, duration, parts)?.let(::add)
                }
            }
        }
        flushSrv2()
    }
}.getOrDefault(emptyList())

private fun readCaptionParts(parser: XmlPullParser, format: LyricsFormat): List<CaptionPart> = buildList {
    val cueDepth = parser.depth
    var segmentDepth = -1
    var offset: Long? = null
    var span = StringBuilder()
    fun appendText(text: String) {
        val cleaned = if (format == LyricsFormat.SRV3) text else decodeLegacyEntity(text)
        if (segmentDepth == -1) add(CaptionPart(cleaned)) else span.append(cleaned)
    }
    while (true) when (parser.next()) {
        XmlPullParser.END_DOCUMENT -> error("Unclosed caption")
        XmlPullParser.TEXT -> appendText(parser.text)
        XmlPullParser.START_TAG -> {
            require(parser.depth <= 32)
            if (parser.name == "br") appendText("\n")
            else if (format == LyricsFormat.SRV3 && parser.name == "s" && segmentDepth == -1) {
                offset = millis(parser.getAttributeValue(null, "t"))
                segmentDepth = parser.depth
            }
        }
        XmlPullParser.END_TAG -> {
            if (parser.depth == cueDepth) break
            if (parser.depth == segmentDepth) {
                add(CaptionPart(span.toString(), offset))
                span = StringBuilder()
                segmentDepth = -1
            }
        }
    }
}

private fun decodeLegacyEntity(text: String): String = legacyHtmlEntity.replace(text) { match ->
    when (match.value) {
        "&amp;" -> "&"
        "&lt;" -> "<"
        "&gt;" -> ">"
        "&quot;" -> "\""
        "&apos;" -> "'"
        "&nbsp;" -> "\u00a0"
        else -> {
            val value = match.value.substring(2, match.value.lastIndex)
            val n = if (value.startsWith('x')) value.drop(1).toIntOrNull(16) else value.toIntOrNull()
            if (n != null && n in 1..0x10ffff && n !in 0xd800..0xdfff) String(Character.toChars(n)) else match.value
        }
    }
}

private fun seconds(raw: String?): Long? = raw?.toDoubleOrNull()
    ?.takeIf { it.isFinite() && it >= 0.0 && it <= maxCaptionTime / 1000.0 }
    ?.let { (it * 1000).roundToLong() }

private fun readSbv(source: String): List<LyricLine> = buildList {
    var start: Long? = null
    var end: Long? = null
    val text = mutableListOf<String>()
    fun flush() {
        val from = start
        val to = end
        if (from != null && to != null && to > from) {
            cueLine(from, to - from, listOf(CaptionPart(text.joinToString("\n"))))?.let(::add)
        }
        start = null
        end = null
        text.clear()
    }
    for (line in source.lineSequence()) {
        val stamp = sbvCue.matchEntire(line.trim())
        if (stamp != null) {
            flush()
            fun timeAt(i: Int): Long? {
                val h = stamp.groupValues[i].toLong()
                val m = stamp.groupValues[i + 1].toLong()
                val s = stamp.groupValues[i + 2].toLong()
                val fraction = stamp.groupValues[i + 3].toLong()
                if (m >= 60 || s >= 60) return null
                return ((h * 3600 + m * 60 + s) * 1000 + fraction).takeIf { it <= maxCaptionTime }
            }
            start = timeAt(1)
            end = timeAt(5)
        } else if (line.isBlank()) {
            flush()
        } else if (start != null) {
            text += line
        }
    }
    flush()
}
