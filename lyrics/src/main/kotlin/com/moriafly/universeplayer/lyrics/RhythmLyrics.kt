package com.moriafly.universeplayer.lyrics

import kotlin.math.roundToLong

internal fun detectRhythmLyrics(source: String): LyricsFormat? = when {
    ultraBpm.containsMatchIn(source.removePrefix("\uFEFF")) && source.lineSequence().any {
        ultraNote.matches(it.trimStart())
    } -> LyricsFormat.ULTRASTAR
    source.lineSequence().any { it.trim().removePrefix("\uFEFF") == "[SyncTrack]" } &&
        source.lineSequence().any { chartEvent.matches(it.trim()) &&
            chartEvent.matchEntire(it.trim())?.groupValues?.get(2)?.startsWith("lyric ") == true } ->
        LyricsFormat.CHART
    else -> null
}

internal fun readRhythmLyrics(source: String, format: LyricsFormat): List<LyricLine> = when (format) {
    LyricsFormat.ULTRASTAR -> readUltraStar(source)
    LyricsFormat.CHART -> readChartLyrics(source)
    else -> emptyList()
}

// UltraStar-Deluxe/format: one chart beat is one quarter of a #BPM beat; #GAP is milliseconds.
private val ultraBpm = Regex("""(?im)^#BPM[ \t]*:""")
private val ultraNote = Regex("""[:*FRG][ \t]+(-?\d+)[ \t]+(\d+)[ \t]+-?\d+[ \t](.+)""")
private val ultraBreak = Regex("""-[ \t]+(-?\d+)(?:[ \t]+(\d+))?[ \t]*""")
private val ultraVoice = Regex("""P([1-9])[ \t]*""")
private data class UltraVoice(var rel: Long = 0, val notes: MutableList<RhythmPart> = mutableListOf())
private data class RhythmPart(val text: String, val from: Long, val to: Long?)

private fun readUltraStar(source: String): List<LyricLine> {
    val lines = source.removePrefix("\uFEFF").lines()
    val headers = lines.takeWhile { it.isBlank() || it.trimStart().startsWith('#') }
        .mapNotNull { line ->
            val tag = line.trim().removePrefix("#")
            val separator = tag.indexOf(':')
            if (separator > 0) tag.substring(0, separator).trim().uppercase() to
                tag.substring(separator + 1).trim() else null
        }.toMap()
    val bpm = headers["BPM"]?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        ?: return emptyList()
    val gap = headers["GAP"]?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
    val version = headers["VERSION"]?.substringBefore('.')?.toIntOrNull()
    if (headers.containsKey("VERSION") && version !in 1..2) return emptyList()
    val relative = headers["RELATIVE"].equals("yes", ignoreCase = true)
    // v2 stores the effective tick rate. Legacy and v1 implicitly multiply by four.
    val millisPerBeat = (if (version == 2) 60_000.0 else 15_000.0) / bpm
    val voices = mutableMapOf<Int, UltraVoice>()
    val results = mutableListOf<LyricLine>()
    var player = 1
    fun finish(voice: UltraVoice) {
        buildRhythmLine(voice.notes)?.let(results::add)
        voice.notes.clear()
    }
    fun timestamp(tick: Long) = rhythmMs(gap + tick * millisPerBeat)
    for (line in lines.dropWhile { it.isBlank() || it.trimStart().startsWith('#') }) {
        val row = line.trimStart()
        if (row.trimEnd() == "E") break
        val selected = ultraVoice.matchEntire(row)
        if (selected != null) {
            player = selected.groupValues[1].toInt()
            continue
        }
        val voice = voices.getOrPut(player) { UltraVoice() }
        val breaker = ultraBreak.matchEntire(row)
        if (breaker != null) {
            val shift = breaker.groupValues[2].toLongOrNull()
            if (relative != (shift != null)) return emptyList()
            finish(voice)
            if (shift != null) {
                if (shift > Long.MAX_VALUE - voice.rel) return emptyList()
                voice.rel += shift
            }
            continue
        }
        val note = ultraNote.matchEntire(row) ?: continue
        val tick = note.groupValues[1].toLongOrNull() ?: continue
        val length = note.groupValues[2].toLongOrNull() ?: continue
        if (tick > Long.MAX_VALUE - voice.rel) continue
        val absolute = tick + voice.rel
        if (absolute > Long.MAX_VALUE - length) continue
        val start = timestamp(absolute) ?: continue
        val end = timestamp(absolute + length) ?: continue
        voice.notes += RhythmPart(note.groupValues[3], start, end)
    }
    voices.values.forEach(::finish)
    return results.sortedBy(LyricLine::timeMillis)
}

private val chartSection = Regex("""\[(\w+)]\s*\{?""")
private val chartProp = Regex("""(\w+)\s*=\s*(.+)""")
private val chartTempo = Regex("""(\d+)\s*=\s*B\s+(\d+)""")
private val chartEvent = Regex("""(\d+)\s*=\s*E\s+"(.*)"""")
private val chartStyle = Regex("""</?(?:b|i|u|s|color|size|font|voffset|align|mark)(?:=[^<>]*)?>""", RegexOption.IGNORE_CASE)

private data class ChartMarker(val tick: Long, val text: String)
private data class ChartSegment(val tick: Long, val millis: Double, val millisPerTick: Double)

// Clone Hero global lyric events in [Events]. Tempo values are BPM * 1000.
private fun readChartLyrics(source: String): List<LyricLine> {
    val tempos = sortedMapOf<Long, Long>()
    val events = mutableListOf<ChartMarker>()
    var section = ""
    var resolution = 0L
    var offsetMillis = 0.0
    for (line in source.removePrefix("\uFEFF").lineSequence()) {
        val row = line.trim()
        val header = chartSection.matchEntire(row)
        if (header != null) {
            section = header.groupValues[1]
            continue
        }
        if (row == "}") section = ""
        when (section) {
            "Song" -> {
                val property = chartProp.matchEntire(row) ?: continue
                when (property.groupValues[1]) {
                    "Resolution" -> resolution = property.groupValues[2].toLongOrNull() ?: 0
                    "Offset" -> offsetMillis = property.groupValues[2].toDoubleOrNull()
                        ?.takeIf { it.isFinite() }?.times(1000) ?: 0.0
                }
            }
            "SyncTrack" -> {
                val bpm = chartTempo.matchEntire(row) ?: continue
                val tick = bpm.groupValues[1].toLongOrNull() ?: continue
                val value = bpm.groupValues[2].toLongOrNull()?.takeIf { it > 0 } ?: continue
                tempos[tick] = value
            }
            "Events" -> {
                val event = chartEvent.matchEntire(row) ?: continue
                val tick = event.groupValues[1].toLongOrNull() ?: continue
                val content = event.groupValues[2]
                if (content == "phrase_start" || content == "phrase_end" || content.startsWith("lyric ")) {
                    events += ChartMarker(tick, content)
                }
            }
        }
    }
    if (resolution <= 0 || !tempos.containsKey(0L)) return emptyList()
    val segments = ArrayList<ChartSegment>(tempos.size)
    for ((tick, bpm) in tempos) {
        val prev = segments.lastOrNull()
        val time = prev?.let { it.millis + (tick - it.tick) * it.millisPerTick } ?: offsetMillis
        segments += ChartSegment(tick, time, 60_000_000.0 / resolution / bpm)
    }
    fun timing(tick: Long): Long? {
        val i = segments.binarySearchBy(tick, selector = ChartSegment::tick)
        val segment = segments[if (i >= 0) i else -i - 2]
        return rhythmMs(segment.millis + (tick - segment.tick) * segment.millisPerTick)
    }
    val output = mutableListOf<LyricLine>()
    val phrase = mutableListOf<RhythmPart>()
    var open = false
    var joined = false
    fun finish(time: Long?) {
        if (phrase.isNotEmpty()) buildRhythmLine(phrase, time)?.let(output::add)
        phrase.clear()
        joined = false
    }
    for ((tick, event) in events.sortedBy(ChartMarker::tick)) {
        val time = timing(tick) ?: continue
        when (event) {
            "phrase_start", "phrase_end" -> {
                finish(time)
                open = event == "phrase_start"
            }
            else -> {
                if (!open) continue
                val marked = event.removePrefix("lyric ").replace(chartStyle, "")
                val content = marked.trimEnd('#', '^', '*', '%', '$').trim()
                if (content.isEmpty() || content == "+") continue
                val joinNext = content.endsWith('-') || content.endsWith('=')
                val printable = content.removeSuffix("-").removeSuffix("=")
                    .replace('_', ' ').replace('§', ' ').replace("/", "").replace("+", "") +
                    if (content.endsWith('=')) "-" else ""
                if (printable.isBlank()) continue
                val prefix = if (phrase.isNotEmpty() && !joined) " " else ""
                phrase += RhythmPart(prefix + printable, time, null)
                joined = joinNext
            }
        }
    }
    finish(null)
    return output
}

private fun rhythmMs(value: Double): Long? = value.takeIf { it.isFinite() && it < Long.MAX_VALUE.toDouble() }
    ?.coerceAtLeast(0.0)?.roundToLong()

private fun buildRhythmLine(parts: List<RhythmPart>, explicitEnd: Long? = null): LyricLine? {
    if (parts.isEmpty()) return null
    val text = parts.joinToString("") { it.text }
    val left = text.indexOfFirst { !it.isWhitespace() }
    if (left < 0) return null
    val right = text.indexOfLast { !it.isWhitespace() } + 1
    var index = 0
    val words = parts.mapIndexedNotNull { i, part ->
        val begin = index
        index += part.text.length
        val start = maxOf(begin + part.text.takeWhile(Char::isWhitespace).length, left)
        val end = minOf(index - part.text.takeLastWhile(Char::isWhitespace).length, right)
        if (start >= end) null else LyricWord(
            part.from,
            start - left,
            end - left,
            part.to ?: parts.getOrNull(i + 1)?.from ?: explicitEnd,
        )
    }
    val first = words.firstOrNull() ?: return null
    return LyricLine(first.timeMillis, text.substring(left, right), words,
        endMillis = explicitEnd ?: words.last().endMillis?.let { words.mapNotNull(LyricWord::endMillis).maxOrNull() })
}
