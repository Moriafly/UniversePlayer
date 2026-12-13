package com.moriafly.universeplayer.lyrics

// Scenarist records carry parity-protected CEA-608 word pairs at an NTSC timecode.
private const val sccHeader = "Scenarist_SCC V1.0"
private val sccRow = Regex("""^([0-9]{2}:[0-9]{2}:[0-9]{2}[:;][0-9]{2})\s+([0-9a-fA-F\s]+)$""")
private const val sccFramesPer1001Seconds = 30_000L
private fun sccFrameMillis(frame: Long) = frame * 1_001_000L / sccFramesPer1001Seconds

private val ttsRow = Regex("""^(\d{1,2}:\d{2}:\d{2}\.\d{2}),(\d{1,2}:\d{2}:\d{2}\.\d{2}),NTP\s+(.+)$""")
private val spruceRows = Regex("""^(\d{2}:\d{2}:\d{2}:\d{2})\s*,\s*(\d{2}:\d{2}:\d{2}:\d{2})\s*,\s*(.+)$""")
private val spruceRate = Regex("""^//\${'$'}SMPTEFormat\s*=\s*(24|25|30)(?:\.0+)?$""", RegexOption.IGNORE_CASE)

internal fun detectBroadcastSubtitleLyrics(source: String): LyricsFormat? {
    val first = source.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
    if (first == sccHeader) return LyricsFormat.SCC
    if (first == "File Format=MacCaption_MCC V1.0") return LyricsFormat.MCC
    if (first != null && ttsRow.matches(first)) return LyricsFormat.TTS
    if (source.lineSequence().any { spruceRate.matches(it.trim()) } &&
        source.lineSequence().any { spruceRows.matches(it.trim()) }) return LyricsFormat.STL
    return null
}

internal fun readBroadcastSubtitleLyrics(source: String, format: LyricsFormat): List<LyricLine> = when (format) {
    LyricsFormat.SCC, LyricsFormat.MCC -> readCaptionWords(source, format)
    LyricsFormat.TTS -> readTimedCaptionRows(source, ttsRow, 100)
    LyricsFormat.STL -> {
        val rate = source.lineSequence()
            .firstNotNullOfOrNull { spruceRate.matchEntire(it.trim())?.groupValues?.get(1)?.toInt() }
        if (rate == null) emptyList() else readTimedCaptionRows(source, spruceRows, rate, spruce = true)
    }
    else -> emptyList()
}

private fun readTimedCaptionRows(source: String, pattern: Regex, rate: Int, spruce: Boolean = false): List<LyricLine> =
    source.lineSequence().mapNotNull { raw ->
        val match = pattern.matchEntire(raw.trim()) ?: return@mapNotNull null
        fun timestamp(stamp: String): Long? {
            val (hours, minutes, seconds, tick) = stamp.split(':', '.').map(String::toInt)
            return captionTime(hours, minutes, seconds, tick, rate)
        }
        val start = timestamp(match.groupValues[1]) ?: return@mapNotNull null
        val stop = timestamp(match.groupValues[2]) ?: return@mapNotNull null
        val text = if (spruce) match.groupValues[3].replace(Regex("""\^[BIU]"""), "") else match.groupValues[3]
        if (stop > start && text.isNotBlank()) LyricLine(start, text.replace('|', '\n').trim(), endMillis = stop) else null
    }.sortedBy(LyricLine::timeMillis).toList()

private fun captionTime(h: Int, m: Int, s: Int, tick: Int, rate: Int): Long? =
    if (m !in 0..59 || s !in 0..59 || tick !in 0 until rate) null
    else ((h * 60L + m) * 60 + s) * 1000 + tick * 1000L / rate

internal fun sccTimecode(stamp: String, rate: Int = 30): Long? {
    val (hours, minutes, seconds, frames) = stamp.split(':', ';').map(String::toLong)
    if (minutes > 59 || seconds > 59 || frames >= rate) return null
    val drop = stamp[8] == ';'
    if (drop && minutes % 10 != 0L && seconds == 0L && frames < 2L) return null
    val minuteOfDay = hours * 60 + minutes
    val dropped = if (drop) 2 * (minuteOfDay - minuteOfDay / 10) else 0
    return (minuteOfDay * 60 + seconds) * rate + frames - dropped
}

private fun sccWord(word: String): Int? {
    if (word.length != 4) return null
    val bits = word.toIntOrNull(16) ?: return null
    if (Integer.bitCount(bits ushr 8) % 2 == 0 || Integer.bitCount(bits and 255) % 2 == 0) return null
    return bits and 0x7f7f // CEA-608 uses odd parity in each byte.
}

private fun sccAscii(c: Int): Char = when (c) {
    0x2a -> 'á'
    0x5c -> 'é'
    0x5e -> 'í'
    0x5f -> 'ó'
    0x60 -> 'ú'
    0x7b -> 'ç'
    0x7c -> '÷'
    0x7d -> 'Ñ'
    0x7e -> 'ñ'
    0x7f -> '█'
    else -> c.toChar()
}

private class CaptionMemory {
    private val rows = sortedMapOf<Int, StringBuilder>()
    private var row = 14
    private var column = 0

    fun clear() {
        rows.clear()
        row = 14
        column = 0
    }

    fun position(row: Int, column: Int) {
        this.row = row
        this.column = column
    }

    fun tab(count: Int) { column = (column + count).coerceAtMost(32) }

    fun put(c: Char) {
        if (column >= 32) return
        val line = rows.getOrPut(row, ::StringBuilder)
        while (line.length <= column) line.append(' ')
        line.setCharAt(column++, c)
    }

    fun backspace() {
        if (column == 0) return
        column--
        val line = rows[row] ?: return
        if (column < line.length) line.setCharAt(column, ' ')
    }

    fun deleteToEnd() {
        val line = rows[row] ?: return
        if (column < line.length) line.setLength(column)
    }

    fun text(): String = rows.values.map { it.toString().trim() }
        .filter(String::isNotEmpty).joinToString("\n")
}

private fun readCaptionWords(source: String, format: LyricsFormat): List<LyricLine> {
    if (detectBroadcastSubtitleLyrics(source) != format) return emptyList()
    val mcc = format == LyricsFormat.MCC
    val mccRate = if (mcc) parseMccRate(source) ?: return emptyList() else null
    var displayed = CaptionMemory()
    var hidden = CaptionMemory()
    var active = false
    var rollUp = false
    var cc1 = true
    var duplicate = -1
    var controlFrame = -2L
    var visibleStart: Long? = null
    val output = mutableListOf<LyricLine>()
    val pacRows = intArrayOf(11, 1, 3, 12, 14, 5, 7, 9)
    val special = "®°½¿™¢£♪à\u00a0èâêîôû"
    val extended1 = "ÁÉÓÚÜü‘¡*’—©℠•“”ÀÂÇÈÊËëÎÏïÔÙùÛ«»"
    val extended2 = "ÃãÍÌìÒòÕõ{}\\^_¦~ÄäÖöß¥¤│ÅåØø┌┐└┘"

    fun finish(at: Long?) {
        val start = visibleStart ?: return
        val text = displayed.text()
        if (text.isNotEmpty() && (at == null || at > start)) output += LyricLine(start, text, endMillis = at)
        visibleStart = null
    }

    var previousLineFrame = -1L
    for (raw in source.lineSequence()) {
        val (start, words) = if (mccRate != null) {
            readMccRow(raw, mccRate) ?: continue
        } else {
            val row = sccRow.matchEntire(raw.trim()) ?: continue
            val time = sccTimecode(row.groupValues[1]) ?: continue
            time to row.groupValues[2].split(Regex("""\s+"""))
        }
        if (start < previousLineFrame) continue
        previousLineFrame = start
        for ((index, token) in words.withIndex()) {
            val word = sccWord(token) ?: continue
            val frame = start + if (mcc) 0 else index
            val at = mccRate?.millis(frame) ?: sccFrameMillis(frame)
            val first = word ushr 8
            val second = word and 0x7f
            if (first in 0x10..0x1f) {
                // Control words (not printable special/extended characters) are conventionally duplicated.
                val control = second in 0x40..0x7f || second in 0x20..0x2f && (first and 7) !in 2..3 ||
                    (first and 7) == 7 && second in 0x21..0x23
                if (control && duplicate == word && frame == controlFrame + 1) { duplicate = -1; continue }
                duplicate = if (control) word else -1
                controlFrame = frame
                cc1 = first < 0x18
                if (!cc1) continue
                val writing = if (rollUp) displayed else hidden
                when {
                    first in 0x14..0x15 && second in 0x20..0x2f -> when (second) {
                        0x20 -> {
                            if (rollUp) { finish(at); displayed.clear() }
                            rollUp = false
                            active = true
                        }
                        0x21 -> if (active) writing.backspace()
                        0x24 -> if (active) writing.deleteToEnd()
                        0x25, 0x26, 0x27 -> {
                            if (!rollUp) { finish(at); displayed.clear() }
                            rollUp = true
                            active = true
                        }
                        0x29, 0x2a, 0x2b -> { finish(at); active = false; rollUp = false }
                        0x2c -> { finish(at); displayed.clear() }
                        0x2d -> if (rollUp) {
                            // A completed roll-up line is a cue. Ignore the carried-over rows
                            // which remain visible after scrolling so their text is not repeated.
                            finish(at)
                            displayed.clear()
                        }
                        0x2e -> hidden.clear()
                        0x2f -> if (active && !rollUp) {
                            finish(at)
                            val old = displayed
                            displayed = hidden
                            hidden = old
                            visibleStart = at
                        }
                    }
                    !active -> Unit
                    second in 0x40..0x7f -> {
                        val rowNumber = pacRows[first and 7] + ((second and 0x20) ushr 5)
                        val indent = if (second and 0x10 == 0) 0 else (second and 0x0e) * 2
                        writing.position(rowNumber - 1, indent)
                    }
                    first == 0x11 && second in 0x20..0x2f -> writing.put(' ') // mid-row style occupies one cell
                    first == 0x11 && second in 0x30..0x3f -> writing.put(special[second - 0x30])
                    first in 0x12..0x13 && second in 0x20..0x3f -> {
                        val characters = if (first == 0x12) extended1 else extended2
                        writing.backspace()
                        writing.put(characters[second - 0x20])
                    }
                    first == 0x17 && second in 0x21..0x23 -> writing.tab(second - 0x20)
                }
            } else if (cc1 && active) {
                duplicate = -1
                val writing = if (rollUp) displayed else hidden
                if (rollUp && visibleStart == null && (first >= 0x20 || second >= 0x20)) visibleStart = at
                if (first >= 0x20) writing.put(sccAscii(first))
                if (second >= 0x20) writing.put(sccAscii(second))
            }
        }
    }
    finish(null)
    return output
}
