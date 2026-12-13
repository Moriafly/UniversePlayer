package com.moriafly.universeplayer.lyrics

import kotlin.math.roundToLong

/* Text and timing subsets of legacy subtitle formats. No styling, script execution or bitmap loading. */
private const val CLOCK = """\d{1,5}:\d{2}:\d{2}"""
private const val FRACTION_CLOCK = """\d{1,5}:\d{2}:\d{2}\.\d{1,6}"""
private const val FRAME = """\d{1,9}"""
private val oldBold = Regex("""</?(?:b|i|u|s|font)(?:[ \t][^<>]*)?>""", RegexOption.IGNORE_CASE)
private val oldBreak = Regex("""\[br]|<br\s*/?>""", RegexOption.IGNORE_CASE)
private val aqtMarker = Regex("""-->>\s*($FRAME)""")
private val dksMarker = Regex("""\[($CLOCK)](.*)""")
private val vktMarker = Regex("""\{($FRAME)[ \t]+(.*)}""")
private val simpleClock = Regex(CLOCK)
private val mpl2Marker = Regex("""\[($FRAME)]\[($FRAME)?](\s*\S.*)""")
private val pjsMarker = Regex("""($FRAME)\s*,\s*($FRAME)\s*,\s*"((?:[^"]|"")*)"\s*""")
private val microDvdMarker = Regex("""\{($FRAME)}\{($FRAME)?}(.*)""")
private val microDvdStyle = Regex("""\{[cCfFoOpPsSyY]:[^{}\r\n]*}""")
private val subViewer2Marker = Regex("""($FRACTION_CLOCK)\s*,\s*($FRACTION_CLOCK)""")
private val mpSubFormat = Regex("""FORMAT\s*=\s*(TIME|\d{1,2})""", RegexOption.IGNORE_CASE)
private val relativeCue = Regex("""([+-]?\d{1,9}(?:\.\d{1,7})?)\s+(\d{1,9}(?:\.\d{1,7})?)""")
private val jacoDirect = Regex("""($FRACTION_CLOCK)\s+($FRACTION_CLOCK)\s+(.+)""")
private val jacoTicks = Regex("""@($FRAME)\s+@($FRAME)\s+(.+)""")
private val jacoRes = Regex("""#(?:T|TIMERES)\s+(\d{1,6})(?:\s+.*)?""", RegexOption.IGNORE_CASE)
private val jacoShift = Regex("""#(?:S|SHIFT)\s+([+-]?\d{1,8}(?:(?:[:.])\d{1,8}){0,3})(?:\s+.*)?""", RegexOption.IGNORE_CASE)
private val jacoStyle = Regex("""^(?:D|JC|JL|JR|VT|VB|VM|VL|VC|VR|NPT|RDB|RDC|RLB|RLC)(?:,[A-Z]+)*[ \t]+""")
private val jacoComment = Regex("""\{[^{}\r\n]*}""")
private val zeroGHeader = Regex("""%[ \t]+Zero[ \t]+G[ \t]+\d+(?:\.\d+)?""", RegexOption.IGNORE_CASE)
private val zeroGRecord = Regex("""E[ \t]+\d{1,6}[ \t]+($FRACTION_CLOCK)[ \t]+($FRACTION_CLOCK)[ \t]+\S+[ \t]+NTP[ \t]+(.+)""", RegexOption.IGNORE_CASE)
private val sstHeader = Regex("""st_format[ \t]+2""", RegexOption.IGNORE_CASE)
private val sstTv = Regex("""TV_Type[ \t]+(PAL|NTSC)""", RegexOption.IGNORE_CASE)
private val sstTape = Regex("""Tape_Type[ \t]+(DROP|NON_DROP)""", RegexOption.IGNORE_CASE)
private val sstRow = Regex("""\d{1,9}\t+($CLOCK[:;]\d{2})\t+($CLOCK[:;]\d{2})\t+(.+)""")
private val sstImage = Regex("""(?i)(?:\.(?:bmp|dib|png|gif|tiff?|jpe?g|tga|pcx|psd|sup|sub))["']?$""")
private const val SUBVIEWER1_START = "******** START SCRIPT ********"
private const val SUBVIEWER1_END = "******** END SCRIPT ********"

internal fun detectLegacySubtitleLyrics(source: String): LyricsFormat? {
    val rows = source.lineSequence().map(String::trim).filter(String::isNotEmpty)
    val first = rows.firstOrNull() ?: return null
    if (zeroGHeader.matches(first)) return LyricsFormat.ZEG
    if (sstHeader.matches(first)) return LyricsFormat.SST
    if (aqtMarker.matches(first)) return LyricsFormat.AQT
    if (mpl2Marker.matches(first)) return LyricsFormat.MPL2
    if (pjsMarker.matches(first)) return LyricsFormat.PJS
    if (microDvdMarker.matches(first) || first.startsWith("{DEFAULT}{}")) return LyricsFormat.MICRODVD
    if (subViewer2Marker.matches(first) || first.equals("[INFORMATION]", true) ||
        rows.take(32).any { it.equals(SUBVIEWER1_START, true) }
    ) return LyricsFormat.SUBVIEWER
    if (vktMarker.matches(first) || first.equals("# <HEAD>", true) && rows.any(vktMarker::matches)) return LyricsFormat.VKT
    val possibleDks = dksMarker.matchEntire(first)?.groupValues?.get(2)
    // Colon-fraction LRC can have the same start stamp, so require an explicit end cue.
    if (!possibleDks.isNullOrBlank() && rows.zipWithNext().any { (line, following) ->
            val start = dksMarker.matchEntire(line) ?: return@any false
            val end = dksMarker.matchEntire(following) ?: return@any false
            start.groupValues[2].isNotBlank() && end.groupValues[2].isBlank() &&
                (legacyClock(end.groupValues[1]) ?: -1) > (legacyClock(start.groupValues[1]) ?: Long.MAX_VALUE)
        }
    ) return LyricsFormat.DKS
    if (rows.take(32).any(mpSubFormat::matches)) return LyricsFormat.MPSUB
    if (jacoDirect.matches(first) || jacoTicks.matches(first) ||
        first.startsWith('#') && rows.any { jacoDirect.matches(it) || jacoTicks.matches(it) }
    ) return LyricsFormat.JSS
    if (simpleClock.matches(first) && simpleClock.matches(rows.drop(1).firstOrNull().orEmpty())) return LyricsFormat.SBT
    return null
}

internal fun readLegacySubtitleLyrics(source: String, format: LyricsFormat): List<LyricLine> = when (format) {
    LyricsFormat.AQT -> readAqt(source)
    LyricsFormat.DKS -> readMarkerRows(source, dksMarker, ::legacyClock)
    LyricsFormat.JSS -> readJaco(source)
    LyricsFormat.MPL2 -> readDecisecondRows(source, mpl2Marker, false)
    LyricsFormat.MPSUB -> readMpSub(source)
    LyricsFormat.PJS -> readDecisecondRows(source, pjsMarker, true)
    LyricsFormat.MICRODVD -> readMicroDvd(source)
    LyricsFormat.SUBVIEWER -> readSubViewer(source)
    LyricsFormat.SBT -> readSbt(source)
    LyricsFormat.SST -> readSst(source)
    LyricsFormat.VKT -> readMarkerRows(source, vktMarker) { it.toLongOrNull()?.times(10) }
    LyricsFormat.ZEG -> source.lineSequence().mapNotNull { raw ->
        val cue = zeroGRecord.matchEntire(raw.trim()) ?: return@mapNotNull null
        lyricCue(legacyClock(cue.groupValues[1]), legacyClock(cue.groupValues[2]),
            cue.groupValues[3].replace(Regex("""[ \t]*\\n[ \t]*"""), "\n"))
    }.toList()
    else -> emptyList()
}.sortedBy(LyricLine::timeMillis)

private fun lyricCue(start: Long?, end: Long?, text: String): LyricLine? {
    if (start == null || end != null && end <= maxOf(start, 0) || text.isBlank()) return null
    return LyricLine(maxOf(start, 0), cleanLegacyCue(text), endMillis = end).takeIf { it.text.isNotBlank() }
}

private fun cleanLegacyCue(text: String): String =
    oldBold.replace(oldBreak.replace(text, "\n"), "").trim()

private fun legacyClock(text: String): Long? {
    val clock = text.substringBefore('.').split(':')
    if (clock.size != 3) return null
    val hour = clock[0].toLongOrNull()?.takeIf { it in 0..99_999 } ?: return null
    val minute = clock[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    val second = clock[2].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    val millis = text.substringAfter('.', "").take(3).padEnd(3, '0').toIntOrNull() ?: return null
    return ((hour * 60 + minute) * 60 + second) * 1000 + millis
}

private fun readMarkerRows(source: String, marker: Regex, time: (String) -> Long?): List<LyricLine> = buildList {
    var previousStart: Long? = null
    var previousText = ""
    for (raw in source.lineSequence()) {
        val line = marker.matchEntire(raw.trim()) ?: continue
        val start = time(line.groupValues[1]) ?: continue
        lyricCue(previousStart, start, previousText)?.let(::add)
        previousStart = start
        previousText = line.groupValues[2]
    }
    lyricCue(previousStart, null, previousText)?.let(::add)
}

private fun readAqt(source: String): List<LyricLine> = buildList {
    var start: Long? = null
    val text = mutableListOf<String>()
    for (raw in source.lineSequence()) {
        val marker = aqtMarker.matchEntire(raw.trim())
        if (marker == null) {
            if (start != null) text.add(raw)
            continue
        }
        // FFmpeg's AQTitle demuxer defaults to 25 fps when no movie rate is available.
        val next = marker.groupValues[1].toLong() * 40
        lyricCue(start, next, text.joinToString("\n"))?.let(::add)
        text.clear()
        start = next
    }
    lyricCue(start, null, text.joinToString("\n"))?.let(::add)
}

private fun readDecisecondRows(source: String, marker: Regex, csv: Boolean): List<LyricLine> =
    source.lineSequence().mapNotNull { raw ->
        val cue = marker.matchEntire(raw.trim()) ?: return@mapNotNull null
        val text = if (csv) cue.groupValues[3].replace("\"\"", "\"") else cue.groupValues[3]
        lyricCue(cue.groupValues[1].toLong() * 100, cue.groupValues[2].toLongOrNull()?.times(100),
            text.split('|').joinToString("\n") { if (csv) it.trim() else it.trim().removePrefix("/") })
    }.toList()

private fun readMicroDvd(source: String): List<LyricLine> = buildList {
    // The FFmpeg MicroDVD demuxer uses 2997/125 when the file provides no fps.
    var fps = 2997.0 / 125
    var knownCue = false
    for (raw in source.lineSequence()) {
        val match = microDvdMarker.matchEntire(raw.trim()) ?: continue
        val a = match.groupValues[1].toLong()
        val b = match.groupValues[2].toLongOrNull()
        val text = match.groupValues[3].trim()
        val embeddedFps = text.toDoubleOrNull()
        if (!knownCue && a <= 1 && embeddedFps != null && embeddedFps in 3.000001..99.999999) {
            fps = embeddedFps
            knownCue = true
            continue
        }
        knownCue = true
        lyricCue((a * 1000 / fps).roundToLong(), b?.let { (it * 1000 / fps).roundToLong() },
            microDvdStyle.replace(text, "").replace('|', '\n'))?.let(::add)
    }
}

private fun readSubViewer(source: String): List<LyricLine> = buildList {
    val rows = source.lines()
    val v1 = rows.indexOfFirst { it.trim().equals(SUBVIEWER1_START, true) }
    var start: Long? = null
    var end: Long? = null
    val text = mutableListOf<String>()
    if (v1 != -1) {
        val delayLine = rows.take(v1).indexOfFirst { it.trim().equals("[DELAY]", true) }
        val delay = if (delayLine == -1) 0 else rows.getOrNull(delayLine + 1)?.trim()?.toIntOrNull()?.times(1000L) ?: 0
        for (raw in rows.drop(v1 + 1)) {
            val line = raw.trim()
            if (line.equals(SUBVIEWER1_END, true) || line.equals("[end]", true)) break
            val stamp = dksMarker.matchEntire(line)?.takeIf { it.groupValues[2].isBlank() }
                ?.groupValues?.get(1)?.let(::legacyClock)
            if (stamp == null) {
                if (start != null) text.add(raw.replace('|', '\n'))
                continue
            }
            val next = stamp + delay
            lyricCue(start, next, text.joinToString("\n"))?.let(::add)
            text.clear()
            start = next
        }
    } else {
        for (raw in rows) {
            val mark = subViewer2Marker.matchEntire(raw.trim())
            if (mark == null) {
                if (start != null && !raw.trim().startsWith("[COLF]", true)) text.add(raw)
                continue
            }
            lyricCue(start, end, text.joinToString("\n"))?.let(::add)
            text.clear()
            start = legacyClock(mark.groupValues[1])
            end = legacyClock(mark.groupValues[2])
        }
    }
    lyricCue(start, end, text.joinToString("\n"))?.let(::add)
}

private fun readSbt(source: String): List<LyricLine> = buildList {
    val rows = source.lines()
    var i = 0
    while (i + 2 < rows.size) {
        val a = rows[i].trim().takeIf(simpleClock::matches)?.let(::legacyClock)
        val b = rows[i + 1].trim().takeIf(simpleClock::matches)?.let(::legacyClock)
        if (a == null || b == null) {
            i++
            continue
        }
        i += 2
        val from = i
        while (i < rows.size && !simpleClock.matches(rows[i].trim())) i++
        lyricCue(a, b, rows.subList(from, i).joinToString("\n"))?.let(::add)
    }
}

private fun readMpSub(source: String): List<LyricLine> = buildList {
    val rows = source.lines()
    val header = rows.indexOfFirst { mpSubFormat.matches(it.trim()) }
    if (header == -1) return@buildList
    val units = mpSubFormat.matchEntire(rows[header].trim())!!.groupValues[1]
    val fps = if (units.equals("TIME", true)) 1 else units.toIntOrNull()?.takeIf { it in 4..99 } ?: return@buildList
    var elapsed = 0.0
    var i = header + 1
    while (i < rows.size) {
        val timing = relativeCue.matchEntire(rows[i++].trim()) ?: continue
        val start = elapsed + timing.groupValues[1].toDouble()
        val end = start + timing.groupValues[2].toDouble()
        val from = i
        while (i < rows.size && rows[i].isNotBlank()) i++
        if (i == from) continue
        elapsed = end
        lyricCue((start * 1000 / fps).roundToLong(), (end * 1000 / fps).roundToLong(),
            rows.subList(from, i).joinToString("\n"))?.let(::add)
    }
}

private fun readJaco(source: String): List<LyricLine> = buildList {
    val rows = source.lines()
    val timeres = rows.firstNotNullOfOrNull { jacoRes.matchEntire(it.trim())?.groupValues?.get(1)?.toLongOrNull() }
        ?.takeIf { it > 0 } ?: 30
    val shift = rows.firstNotNullOfOrNull { jacoShift.matchEntire(it.trim())?.groupValues?.get(1) }
        ?.let { jacoShiftTicks(it, timeres) } ?: 0
    fun time(value: String): Long? {
        val ticks = if (':' !in value) value.toLongOrNull() else jacoClockTicks(value, timeres)
        return ticks?.let { ((it + shift) * 1000) / timeres }
    }
    var i = 0
    while (i < rows.size) {
        val raw = rows[i++].trim()
        val cue = jacoDirect.matchEntire(raw) ?: jacoTicks.matchEntire(raw) ?: continue
        var text = StringBuilder(cue.groupValues[3])
        while (text.lastOrNull() == '\\' && i < rows.size) {
            text.setLength(text.length - 1)
            text.append(rows[i++].trimStart())
        }
        lyricCue(time(cue.groupValues[1]), time(cue.groupValues[2]),
            jacoStyle.replaceFirst(jacoComment.replace(text.toString(), ""), "")
                .replace("\\n", "\n").replace('~', ' '))?.let(::add)
    }
}

private fun jacoClockTicks(value: String, timeres: Long): Long? {
    val whole = legacyClock(value.substringBefore('.')) ?: return null
    val tick = value.substringAfter('.').toLongOrNull() ?: return null
    return whole / 1000 * timeres + tick
}

private fun jacoShiftTicks(value: String, timeres: Long): Long {
    val pieces = value.removePrefix("-").removePrefix("+").split(':', '.').map { it.toLongOrNull() ?: return 0 }
    val tick = pieces.last()
    val seconds = pieces.getOrNull(pieces.lastIndex - 1) ?: 0
    val minutes = pieces.getOrNull(pieces.lastIndex - 2) ?: 0
    val hours = pieces.getOrNull(pieces.lastIndex - 3) ?: 0
    val amount = (((hours * 60 + minutes) * 60 + seconds) * timeres) + tick
    return if (value.startsWith('-')) -amount else amount
}

private fun readSst(source: String): List<LyricLine> = buildList {
    val rows = source.lines()
    val mode = rows.firstNotNullOfOrNull { sstTv.matchEntire(it.trim())?.groupValues?.get(1) } ?: return@buildList
    val pal = mode.equals("PAL", true)
    val tape = rows.firstNotNullOfOrNull { sstTape.matchEntire(it.trim())?.groupValues?.get(1) }
    if (!pal && tape == null) return@buildList
    val drop = !pal && tape.equals("DROP", true)
    fun clock(value: String): Long? {
        val whole = legacyClock(value.dropLast(3)) ?: return null
        val ordinal = value.takeLast(2).toLong()
        if (pal) return (whole + ordinal * 40).takeIf { ordinal < 25 }
        if (ordinal >= 30) return null
        val seconds = whole / 1000
        val minutes = seconds / 60
        if (drop && minutes % 10 != 0L && seconds % 60 == 0L && ordinal < 2) return null
        val frames = seconds * 30 + ordinal - if (drop) 2 * (minutes - minutes / 10) else 0
        return frames * 100_100 / 3000
    }
    for (raw in rows) {
        val cue = sstRow.matchEntire(raw.trim()) ?: continue
        val text = cue.groupValues[3].trim()
        if (sstImage.containsMatchIn(text)) continue // Bitmap event, not visible text.
        lyricCue(clock(cue.groupValues[1]), clock(cue.groupValues[2]), text)?.let(::add)
    }
}
