package com.moriafly.universeplayer.lyrics

import android.util.Xml
import java.io.StringReader
import kotlin.math.roundToLong
import org.xmlpull.v1.XmlPullParser

private const val MARKUP_MAX_CHARS = 1024 * 1024
private const val MARKUP_MAX_NODES = 32_768
private const val MARKUP_MAX_DEPTH = 24
private const val MARKUP_MAX_TIME = 365L * 24 * 60 * 60 * 1000
private val markName = Regex("""<(?:[\w.-]+:)?([\w.-]+)(?=[\s>/])""")
private val clockOffset = Regex("""^(\d+(?:\.\d+)?|\.\d+)(ms|min|s|h)?$""", RegexOption.IGNORE_CASE)
private val loosePrefix = Regex("""<(/?)([a-z][a-z0-9:-]*)(?=[\s>/])""", RegexOption.IGNORE_CASE)
private val looseAttr = Regex("""([a-z][a-z0-9:_-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>]+))""", RegexOption.IGNORE_CASE)
private val looseEntity = Regex("""&(?:amp|lt|gt|quot|apos|nbsp|lrm|rlm|#\d{1,7}|#x[0-9a-f]{1,6});""", RegexOption.IGNORE_CASE)
private val markupSpaces = Regex("""[\t\n\r ]+""")

internal fun detectMarkupSubtitleLyrics(source: String): LyricsFormat? {
    if (source.length > MARKUP_MAX_CHARS) return null
    return when (markupRoot(source.removePrefix("\uFEFF"))) {
        "cmml" -> LyricsFormat.CMML
        "window" -> LyricsFormat.REALTEXT
        "sami" -> LyricsFormat.SAMI
        "smil" -> LyricsFormat.SMIL
        "smiltext" -> LyricsFormat.SMILTEXT
        "text3gtrack" -> LyricsFormat.TEXML
        "textstream" -> LyricsFormat.TTXT
        "usfsubtitles" -> LyricsFormat.USF
        else -> null
    }
}

private fun markupRoot(source: String): String? {
    var cursor = 0
    while (cursor < source.length) {
        if (source[cursor].isWhitespace()) {
            cursor++
            continue
        }
        val close = when {
            source.startsWith("<?", cursor) -> "?>"
            source.startsWith("<!--", cursor) -> "-->"
            source.startsWith("<!DOCTYPE", cursor, ignoreCase = true) -> {
                val declaration = source.indexOf('>', cursor + 9)
                if (declaration < 0) return null
                val bracket = source.indexOf('[', cursor + 9)
                if (bracket in (cursor + 9) until declaration) "]>" else ">"
            }
            else -> return markName.matchAt(source, cursor)?.groupValues?.get(1)?.lowercase()
        }
        val end = source.indexOf(close, cursor + 2)
        if (end < 0) return null
        cursor = end + close.length
    }
    return null
}

internal fun readMarkupSubtitleLyrics(source: String, format: LyricsFormat): List<LyricLine> {
    if (source.length > MARKUP_MAX_CHARS) return emptyList()
    val text = source.removePrefix("\uFEFF")
    if (format == LyricsFormat.REALTEXT) return readLooseCues(text, false)
    if (format == LyricsFormat.SAMI) return readLooseCues(text, true)
    val root = readMarkupTree(text) ?: return emptyList()
    val lines = when (format) {
        LyricsFormat.CMML -> readCmml(root)
        LyricsFormat.SMIL, LyricsFormat.SMILTEXT -> readSmil(root)
        LyricsFormat.TEXML -> readTexml(root)
        LyricsFormat.TTXT -> readTtxt(root)
        LyricsFormat.USF -> readUsf(root)
        else -> emptyList()
    }
    return lines.sortedBy(LyricLine::timeMillis)
}

private data class MarkupTag(
    val name: String,
    val attributes: Map<String, String>,
    val children: MutableList<Any> = mutableListOf(),
) {
    fun a(name: String): String? = attributes[name.lowercase()]
    fun tags(name: String? = null): List<MarkupTag> =
        children.filterIsInstance<MarkupTag>().filter { name == null || it.name == name }

    fun flatten(): String = buildString {
        for (child in children) when (child) {
            is String -> append(child)
            is MarkupTag -> when (child.name) {
                "br" -> append('\n')
                "image", "img", "metadata", "script", "style", "audio", "video" -> Unit
                else -> append(child.flatten())
            }
        }
    }
}

private fun readMarkupTree(source: String): MarkupTag? = runCatching {
    if (source.contains("<!ENTITY", ignoreCase = true)) return null
    val parser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        // A legacy external DOCTYPE declaration may be present, but never load
        // its DTD. Refuse internal subsets and all non-built-in entities.
        if (getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        }
        setInput(StringReader(source))
    }
    val pending = ArrayDeque<MarkupTag>()
    var root: MarkupTag? = null
    var count = 0
    while (true) {
        when (parser.nextToken()) {
            XmlPullParser.DOCDECL -> if (parser.text.orEmpty().contains('[')) return null
            XmlPullParser.START_TAG -> {
                if (++count > MARKUP_MAX_NODES || pending.size >= MARKUP_MAX_DEPTH) return null
                val attrs = buildMap {
                    for (i in 0 until parser.attributeCount) {
                        put(parser.getAttributeName(i).lowercase(), parser.getAttributeValue(i))
                    }
                }
                val node = MarkupTag(parser.name.lowercase(), attrs)
                if (pending.isEmpty()) {
                    if (root != null) return null
                    root = node
                } else pending.last().children.add(node)
                pending.addLast(node)
            }
            XmlPullParser.END_TAG -> pending.removeLast()
            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.IGNORABLE_WHITESPACE ->
                pending.lastOrNull()?.children?.add(parser.text.orEmpty())
            XmlPullParser.ENTITY_REF -> {
                val resolved = when (parser.name) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    else -> if (parser.name?.startsWith('#') == true) parser.text ?: return null else return null
                }
                pending.lastOrNull()?.children?.add(resolved)
            }
            XmlPullParser.END_DOCUMENT -> break
        }
    }
    root.takeIf { pending.isEmpty() }
}.getOrNull()

/** SMIL/NPT clock and offsets. No event expressions, SMPTE clocks, or URLs. */
private fun markupClock(source: String?): Long? {
    val value = source?.trim()?.removePrefix("npt:")?.trim()?.removePrefix("+") ?: return null
    val offset = clockOffset.matchEntire(value)
    val millis = if (offset != null) {
        val amount = offset.groupValues[1].toDoubleOrNull() ?: return null
        amount * when (offset.groupValues[2].lowercase()) {
            "ms" -> 1
            "min" -> 60_000
            "h" -> 3_600_000
            else -> 1_000
        }
    } else {
        val parts = value.replace(',', '.').split(':')
        if (parts.size !in 2..4) return null
        if (parts.any { it.isEmpty() || it.any { c -> c !in '0'..'9' && c != '.' } }) return null
        val second = parts.last().toDoubleOrNull()?.takeIf { it in 0.0..<60.0 } ?: return null
        val minute = parts[parts.size - 2].toLongOrNull() ?: return null
        val hour = if (parts.size >= 3) parts[parts.size - 3].toLongOrNull() ?: return null else 0L
        val day = if (parts.size == 4) parts.first().toLongOrNull() ?: return null else 0L
        if ((parts.size >= 3 && minute > 59) || (parts.size == 4 && hour > 23)) return null
        day * 86_400_000.0 + hour * 3_600_000.0 + minute * 60_000.0 + second * 1_000.0
    }
    return millis.takeIf { it in 0.0..MARKUP_MAX_TIME.toDouble() }?.roundToLong()
}

private fun readCmml(root: MarkupTag): List<LyricLine> = root.tags("clip").mapNotNull { clip ->
    val start = markupClock(clip.a("start")) ?: return@mapNotNull null
    val description = clip.tags("desc").firstOrNull()?.flatten()?.trim().orEmpty()
    val end = markupClock(clip.a("end"))
    if (description.isBlank() || (end != null && end <= start)) null else LyricLine(start, description, endMillis = end)
}

private fun readUsf(root: MarkupTag): List<LyricLine> = root.tags("subtitles").firstOrNull()?.tags("subtitle").orEmpty().mapNotNull { cue ->
    val start = markupClock(cue.a("start")) ?: return@mapNotNull null
    val end = markupClock(cue.a("stop")) ?: markupClock(cue.a("duration"))?.let { start + it }
    val text = cue.tags("text").joinToString("\n") { it.flatten().trim() }
    if (text.isBlank() || (end != null && end <= start)) null else LyricLine(start, text, endMillis = end)
}

private fun ttxtText(value: String): String {
    val text = value.trim()
    if (text.length < 2 || text.first() != '\'' || text.last() != '\'') return value
    // GPAC wraps lines in single quotes; spaces between quoted lines are
    // separators, but apostrophes followed by a letter are normally text.
    val lines = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        if (text[start] != '\'') return value
        var close = text.indexOf('\'', start + 1)
        while (close in 0 until text.lastIndex &&
            !text[close + 1].isWhitespace() && text[close + 1] != '\''
        ) close = text.indexOf('\'', close + 1)
        if (close < 0) return value
        lines.add(text.substring(start + 1, close))
        start = close + 1
        while (start < text.length && text[start].isWhitespace()) start++
    }
    return lines.joinToString("\n")
}

private fun readTtxt(root: MarkupTag): List<LyricLine> = buildList {
    val samples = root.tags("textsample").mapNotNull { node ->
        val start = node.a("sampletime")?.let { markupClock(it) ?: return@mapNotNull null } ?: 0L
        start to node
    }.sortedBy { it.first }
    for ((i, pair) in samples.withIndex()) {
        val (start, node) = pair
        val text = ttxtText(node.a("text").orEmpty())
        if (text.isBlank()) continue
        val end = samples.getOrNull(i + 1)?.first?.takeIf { it > start }
        val karaoke = node.tags("karaoke").firstOrNull()
        var wordStart = markupClock(karaoke?.a("starttime")) ?: 0L
        val words = buildList {
            for (range in karaoke?.tags("karaokerange").orEmpty()) {
                val wordEnd = markupClock(range.a("endtime")) ?: continue
                val from = range.a("fromchar")?.toIntOrNull() ?: 0
                val to = range.a("tochar")?.toIntOrNull() ?: 0
                if (wordEnd > wordStart && (end == null || start + wordEnd <= end) && from in 0 until text.length && to in (from + 1)..text.length) {
                    add(LyricWord(start + wordStart, from, to, start + wordEnd))
                }
                if (wordEnd > wordStart) wordStart = wordEnd
            }
        }
        add(LyricLine(start, text, words, endMillis = end))
    }
}

private fun readTexml(root: MarkupTag): List<LyricLine> = buildList {
    val scale = root.a("timescale")?.let { it.toLongOrNull()?.takeIf { n -> n in 1..1_000_000_000 } ?: return@buildList } ?: 600L
    val limit = MARKUP_MAX_TIME * scale / 1000
    fun at(ticks: Long): Long = ticks * 1000 / scale
    var cursor = 0L
    for (sample in root.tags("sample")) {
        val duration = sample.a("duration")?.toLongOrNull()?.takeIf { it in 0..(limit - cursor) } ?: break
        val end = cursor + duration
        val data = sample.tags("sampledata").firstOrNull()
        val markers = mutableMapOf<String, Int>()
        val text = buildString {
            for (run in data?.tags("text").orEmpty()) for (part in run.children) when (part) {
                is String -> append(part)
                is MarkupTag -> if (part.name == "marker") part.a("id")?.let { markers[it] = length }
            }
        }
        if (text.isNotBlank() && at(end) > at(cursor)) {
            val karaoke = data?.tags("karaoke")?.firstOrNull()
            val words = buildList {
                var wordCursor = karaoke?.a("starttime")?.toLongOrNull()?.takeIf { it in 0..duration } ?: 0L
                for (run in karaoke?.tags("run").orEmpty()) {
                    val span = run.a("duration")?.toLongOrNull()?.takeIf { it in 0..(duration - wordCursor) } ?: break
                    val start = at(cursor + wordCursor)
                    val until = at(cursor + wordCursor + span)
                    val from = markers[run.a("startmarker")]
                    val to = markers[run.a("endmarker")]
                    if (from != null && to != null && from < to && until > start) add(LyricWord(start, from, to, until))
                    wordCursor += span
                }
            }
            add(LyricLine(at(cursor), text, words, endMillis = at(end)))
        }
        cursor = end
    }
}

private data class LooseCue(val start: Long, val explicitEnd: Long?, val tracks: Map<String, String>)

private data class LooseTag(val start: Int, val end: Int, val closing: Boolean, val name: String, val attributes: String)

private fun looseTags(source: String): Sequence<LooseTag> = sequence {
    var cursor = 0
    while (cursor < source.length) {
        val left = source.indexOf('<', cursor)
        if (left < 0) break
        if (source.startsWith("<!--", left)) {
            val right = source.indexOf("-->", left + 4).takeIf { it >= 0 }?.plus(3) ?: source.length
            yield(LooseTag(left, right, false, "", ""))
            cursor = right
            continue
        }
        val start = loosePrefix.matchAt(source, left)
        if (start == null) {
            cursor = left + 1
            continue
        }
        val attributes = start.range.last + 1
        var right = attributes
        var quote: Char? = null
        while (right < source.length) {
            val char = source[right]
            if (quote != null) {
                if (quote == char) quote = null
            } else when (char) {
                '\'', '"' -> quote = char
                '>', '<' -> break
            }
            right++
        }
        if (right < source.length && source[right] == '>') {
            yield(LooseTag(left, right + 1, start.groupValues[1] == "/", start.groupValues[2].lowercase(),
                source.substring(attributes, right)))
            cursor = right + 1
        } else cursor = right.coerceAtLeast(left + 1)
    }
}

private fun readLooseCues(source: String, sami: Boolean): List<LyricLine> {
    // SAMI and RealText both use HTML-like tags with optional closing tags.
    // Scan inert text instead of trying to repair HTML or executing it.
    val cues = mutableListOf<LooseCue>()
    var position = 0
    var start: Long? = null
    var end: Long? = null
    var defaultDuration: Long? = null
    var hidden: String? = null
    var activeTrack = ""
    val captions = linkedMapOf<String, StringBuilder>()
    fun append(value: String) {
        if (start != null && hidden == null) captions.getOrPut(activeTrack) { StringBuilder() }.append(value)
    }
    fun flush() {
        val begin = start ?: return
        val tracks = captions.mapValues { (_, text) -> cleanLooseCaption(text.toString()) }
        cues += LooseCue(begin, end, tracks)
        captions.clear()
        activeTrack = ""
        start = null
        end = null
    }

    val timingTag = if (sami) "sync" else "time"
    for (tag in looseTags(source)) {
        append(source.substring(position, tag.start))
        position = tag.end
        val closing = tag.closing
        val name = tag.name
        if (hidden != null) {
            if (closing && name == hidden) hidden = null
            continue
        }
        if (!closing && name in setOf("script", "style")) {
            hidden = name.takeUnless { tag.attributes.trimEnd().endsWith('/') }
            continue
        }
        val attrs by lazy {
            looseAttr.findAll(tag.attributes).associate { match ->
                val value = (2..4).firstNotNullOfOrNull { match.groups[it]?.value }.orEmpty()
                match.groupValues[1].lowercase() to value.trim().trimEnd('/')
            }
        }
        when {
            closing && name in setOf("body", "sami", "window") -> flush()
            !closing && name == timingTag -> {
                flush()
                start = if (sami) attrs["start"]?.toLongOrNull()?.takeIf { it in 0..MARKUP_MAX_TIME }
                    else attrs["begin"]?.let(::markupClock) ?: attrs["end"]?.let(::markupClock)?.let { 0L }
                end = if (sami) null else markupClock(attrs["end"])
            }
            !sami && !closing && name == "window" -> defaultDuration = markupClock(attrs["duration"])
            !closing && name == "p" && sami -> {
                activeTrack = attrs["class"].orEmpty().lowercase()
                captions.getOrPut(activeTrack) { StringBuilder() }
            }
            !closing && name == "br" -> append("\u0001")
            !closing && name == "clear" && !sami -> captions.clear()
        }
    }
    append(source.substring(position))
    flush()
    val ordered = cues.sortedBy(LooseCue::start)
    // Stable language: once selected, a missing track is a clearing cue, not
    // permission to display a different language from the same SAMI file.
    val track = ordered.firstNotNullOfOrNull { cue ->
        cue.tracks.entries.firstOrNull { it.value.isNotBlank() }?.key
    } ?: return emptyList()
    return ordered.mapIndexedNotNull { index, cue ->
        val lyric = cue.tracks[track].orEmpty()
        if (lyric.isBlank()) return@mapIndexedNotNull null
        val until = cue.explicitEnd?.takeIf { it > cue.start }
            ?: ordered.getOrNull(index + 1)?.start?.takeIf { it > cue.start }
            ?: defaultDuration?.let { cue.start + it }
        LyricLine(cue.start, lyric, endMillis = until)
    }
}

private fun cleanLooseCaption(text: String): String = looseEntity.replace(text) { match ->
    val value = match.value.substring(1, match.value.lastIndex).lowercase()
    when (value) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp" -> "\u00a0"
        "lrm" -> "\u200e"
        "rlm" -> "\u200f"
        else -> {
            val code = if (value.startsWith("#x")) value.drop(2).toIntOrNull(16) else value.drop(1).toIntOrNull()
            if (code != null && code in 1..0x10ffff && code !in 0xd800..0xdfff) String(Character.toChars(code))
            else match.value
        }
    }
}.split('\u0001').joinToString("\n") { markupSpaces.replace(it, " ").trim() }.trim()

private fun readSmil(root: MarkupTag): List<LyricLine> = buildList {
    // Temporal markers can repeat a cumulative caption. Bound the expansion,
    // not just the XML document, to avoid repeatedly copying a huge cue.
    var remainingChars = 2 * MARKUP_MAX_CHARS
    fun reserve(length: Int): Boolean {
        if (length > remainingChars) return false
        remainingChars -= length
        return true
    }
    fun walk(node: MarkupTag, base: Long, parentEnd: Long?): Long? {
        if (node.a("repeatcount")?.let { it != "1" } == true || node.a("repeatdur") != null) return null
        val start = base + (node.a("begin")?.let { markupClock(it) ?: return null } ?: 0L)
        val explicitEnd = node.a("end")?.let { markupClock(it) ?: return null }?.let { base + it }
        val duration = node.a("dur")?.let { markupClock(it) ?: return null }?.let { start + it }
        val end = listOfNotNull(explicitEnd, duration, parentEnd).minOrNull()
        if (start > MARKUP_MAX_TIME || (end != null && end <= start)) return null
        return when (node.name) {
            "smiltext" -> {
                if (node.a("src") != null) return end
                addAll(readInlineSmil(node, start, end, ::reserve))
                end
            }
            "smil", "body", "seq", "par" -> {
                val sequential = node.name == "seq" || node.name == "body"
                var cursor = start
                var latest: Long? = start
                for (child in node.tags()) {
                    if (child.name in setOf("head", "layout", "metadata")) continue
                    val childEnd = walk(child, if (sequential) cursor else start, end)
                    if (sequential && childEnd == null) {
                        latest = null
                        break
                    }
                    if (childEnd == null) latest = null
                    else if (latest != null) latest = maxOf(latest, childEnd)
                    if (sequential && childEnd != null) cursor = childEnd
                }
                end ?: latest?.takeIf { it > start }
            }
            // An external media item can occupy a declared time in a sequence,
            // but is never opened, fetched, or transcribed by the player.
            else -> end
        }
    }
    walk(root, 0, null)
}

private fun readInlineSmil(
    node: MarkupTag, start: Long, end: Long?, reserve: (Int) -> Boolean,
): List<LyricLine> = buildList {
    var cursor = start
    var active = true
    val text = StringBuilder()
    fun emit(until: Long?) {
        if (text.isEmpty() || (until != null && until <= cursor)) return
        if (!reserve(text.length)) {
            active = false
            return
        }
        val caption = text.split('\n').joinToString("\n") { markupSpaces.replace(it, " ").trim() }.trim()
        if (caption.isNotBlank() && (until == null || until > cursor)) {
            add(LyricLine(cursor, caption, endMillis = until))
        }
    }
    fun content(children: List<Any>) {
        for (part in children) {
            if (!active) break
            when (part) {
                is String -> text.append(part.replace('\n', ' '))
                is MarkupTag -> when (part.name) {
                    "br" -> text.append('\n')
                    "div", "p", "span" -> {
                        content(part.children)
                        if (part.name != "span") text.append('\n')
                    }
                    "tev", "clear" -> {
                        val absolute = part.a("begin")
                        val relative = part.a("next")
                        val moment = when {
                            absolute != null && relative == null -> markupClock(absolute)?.let { start + it }
                            relative != null && absolute == null -> markupClock(relative)?.let { cursor + it }
                            else -> null
                        }
                        if (moment == null || moment < cursor || moment > MARKUP_MAX_TIME) {
                            // An unresolvable event cannot be placed on the song timeline.
                            active = false
                        } else if (end != null && moment >= end) {
                            emit(end)
                            active = false
                        } else {
                            emit(moment)
                            cursor = moment
                            if (part.name == "clear") text.setLength(0)
                        }
                    }
                }
            }
        }
    }
    content(node.children)
    if (active) emit(end)
}
