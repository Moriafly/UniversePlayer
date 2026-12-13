package com.moriafly.universeplayer.lyrics

private val vttHeader = Regex("""^WEBVTT(?:[ \t].*)?$""")
private val srtTiming = Regex("""^(\d{2,6}:\d\d:\d\d[,.]\d{3})\s+-->\s+(\d{2,6}:\d\d:\d\d[,.]\d{3})(?:[ \t].*)?$""")
private val vttTiming = Regex("""^((?:\d{2,6}:)?\d\d:\d\d\.\d{3})\s+-->\s+((?:\d{2,6}:)?\d\d:\d\d\.\d{3})(?:[ \t].*)?$""")
private val assStamp = Regex("""\d{1,6}:\d\d:\d\d\.\d{2}""")
private val section = Regex("""^\[[^\]]+]$""")
private val subtitleMarkup = Regex(
    """</?(?:b|i|u|s|font|c|v|lang|ruby|rt)(?=[\s.>/])[^<>]*>|<(?:(?:\d{2,6}:)?\d\d:\d\d\.\d{3})>""",
    RegexOption.IGNORE_CASE,
)
private val rubyAnnotation = Regex("""<rt>.*?</rt>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val breakTag = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val entity = Regex("""&(?:amp|lt|gt|quot|apos|nbsp|lrm|rlm|#\d{1,7}|#x[\da-fA-F]{1,6});""")
private val assOverride = Regex("""\{[^{}]*}""")
private val drawingMode = Regex("""\\p(\d+)""")

internal fun detectSubtitleFormat(source: String): LyricsFormat? {
    val first = source.lineSequence().firstOrNull { it.isNotBlank() }?.trimEnd().orEmpty()
    if (vttHeader.matches(first)) return LyricsFormat.WEBVTT
    if (first.equals("[Script Info]", true) || first.equals("[Events]", true) ||
        first.equals("[V4 Styles]", true) || first.equals("[V4+ Styles]", true)
    ) {
        val ssa = source.lineSequence().any {
            val line = it.trim()
            line.equals("[V4 Styles]", true) || line.startsWith("ScriptType:", true) &&
                line.substringAfter(':').trim().equals("v4.00", true)
        }
        return if (ssa) LyricsFormat.SSA else LyricsFormat.ASS
    }
    if (srtTiming.matches(first.trim())) return LyricsFormat.SRT
    if (first.trim().let { it.isNotEmpty() && it.all(Char::isDigit) }) {
        val second = source.lineSequence().filter { it.isNotBlank() }.drop(1).firstOrNull().orEmpty().trim()
        if (srtTiming.matches(second)) return LyricsFormat.SRT
    }
    return null
}

internal fun readSubtitles(source: String, format: LyricsFormat): List<LyricLine> = when (format) {
    LyricsFormat.SRT -> readCueBlocks(source, false)
    LyricsFormat.WEBVTT -> readCueBlocks(source, true)
    LyricsFormat.ASS, LyricsFormat.SSA -> readAss(source, format == LyricsFormat.SSA)
    else -> emptyList()
}.sortedBy(LyricLine::timeMillis)

private fun cueTime(value: String): Long? {
    val parts = value.replace(',', '.').split(':', '.')
    val fraction = parts.last().toLongOrNull() ?: return null
    val seconds = parts[parts.lastIndex - 1].toLongOrNull()?.takeIf { it in 0..59 } ?: return null
    val minutes = parts[parts.lastIndex - 2].toLongOrNull()?.takeIf { it in 0..59 } ?: return null
    val hours = if (parts.size == 4) parts.first().toLongOrNull() ?: return null else 0L
    return hours * 3_600_000 + minutes * 60_000 + seconds * 1000 + if (parts.last().length == 2) fraction * 10 else fraction
}

private fun readCueBlocks(source: String, webVtt: Boolean): List<LyricLine> = buildList {
    val timing = if (webVtt) vttTiming else srtTiming
    val block = mutableListOf<String>()
    fun flush() {
        if (block.isEmpty()) return
        val first = block.first().trim()
        val metadata = webVtt && (vttHeader.matches(first) || first == "NOTE" || first.startsWith("NOTE ") ||
            first.startsWith("NOTE\t") || first == "STYLE" || first == "REGION")
        if (!metadata) {
            val firstTiming = timing.matchEntire(first)
            val timingIndex = if (firstTiming == null) 1 else 0
            val match = firstTiming ?: block.getOrNull(1)?.trim()?.let(timing::matchEntire)
            if (match != null) {
                val start = cueTime(match.groupValues[1])
                val end = cueTime(match.groupValues[2])
                if (start != null && end != null && end > start) {
                    val payload = block.drop(timingIndex + 1).joinToString("\n")
                    val text = cleanCueText(payload)
                    if (text.isNotBlank()) add(LyricLine(start, text, endMillis = end))
                }
            }
        }
        block.clear()
    }
    for (line in source.lineSequence()) {
        if (line.isBlank()) flush() else block += line
    }
    flush()
}

private fun cleanCueText(source: String): String {
    val text = subtitleMarkup.replace(breakTag.replace(rubyAnnotation.replace(source, ""), "\n"), "")
    return entity.replace(text) { match ->
        val name = match.value.substring(1, match.value.lastIndex)
        when (name) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> "\u00a0"
            "lrm" -> "\u200e"
            "rlm" -> "\u200f"
            else -> {
                val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
                if (code != null && code in 1..0x10ffff && code !in 0xd800..0xdfff) {
                    String(Character.toChars(code))
                } else match.value
            }
        }
    }.trim()
}

private fun readAss(source: String, ssa: Boolean): List<LyricLine> = buildList {
    val defaultFields = listOf(if (ssa) "Marked" else "Layer", "Start", "End", "Style", "Name",
        "MarginL", "MarginR", "MarginV", "Effect", "Text")
    var inEvents = false
    var fields = defaultFields
    for (raw in source.lineSequence()) {
        val line = raw.trim()
        if (section.matches(line)) {
            inEvents = line.equals("[Events]", true)
            fields = defaultFields
        } else if (inEvents && line.startsWith("Format:", true)) {
            fields = line.substringAfter(':').split(',').map(String::trim)
        } else if (inEvents && line.startsWith("Dialogue:", true)) {
            // Text is the last field and may itself contain commas.
            if (!fields.last().equals("Text", true)) continue
            val startIndex = fields.indexOfFirst { it.equals("Start", true) }
            val endIndex = fields.indexOfFirst { it.equals("End", true) }
            if (startIndex == -1 || endIndex == -1) continue
            val values = line.substringAfter(':').split(',', limit = fields.size)
            if (values.size != fields.size) continue
            val start = values[startIndex].trim().takeIf(assStamp::matches)?.let(::cueTime) ?: continue
            val end = values[endIndex].trim().takeIf(assStamp::matches)?.let(::cueTime) ?: continue
            if (end <= start) continue
            val text = cleanAssText(values.last())
            if (text.isNotBlank()) add(LyricLine(start, text, endMillis = end))
        }
    }
}

internal fun cleanAssText(payload: String): String = buildString {
    var cursor = 0
    var drawing = false
    for (match in assOverride.findAll(payload)) {
        if (!drawing) append(payload, cursor, match.range.first)
        drawingMode.findAll(match.value).lastOrNull()?.let { drawing = it.groupValues[1].any { digit -> digit != '0' } }
        cursor = match.range.last + 1
    }
    if (!drawing) append(payload, cursor, payload.length)
}.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", "\u00a0").trim()
