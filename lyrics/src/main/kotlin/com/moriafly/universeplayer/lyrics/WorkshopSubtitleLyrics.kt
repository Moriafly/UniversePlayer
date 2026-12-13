package com.moriafly.universeplayer.lyrics

import java.nio.charset.Charset

// ViPlay, Sasami2K and Stream SubText syntax as emitted by Subtitle Workshop.
private val vsfHeader = "{* VIPLAY SUBTITLE FILE *}"
private const val workshopStampPattern = """\d{1,6}:[0-5]\d:[0-5]\d[,.]\d{1,3}"""
private val vsfRow = Regex("""^($workshopStampPattern)\s*-\s*($workshopStampPattern)\s*=(.*)$""")
private val sasamiStart = Regex("""^;set\.time\.start=(\d{1,12})$""", RegexOption.IGNORE_CASE)
private val sstHeader = Regex("""^SST\s+\d+(?:\.\d+)+$""", RegexOption.IGNORE_CASE)
private val simpleStyle = Regex("""</?(?:b|i|u|font)(?:\s+[^<>]*)?>""", RegexOption.IGNORE_CASE)
private val workshopTime = TtmlTiming()

internal fun detectWorkshopSubtitles(source: String): LyricsFormat? {
    var streamHeader = false
    for (raw in source.lineSequence()) {
        val line = raw.trim()
        if (line.equals(vsfHeader, true) || vsfRow.matches(line)) return LyricsFormat.VSF
        if (sasamiStart.matches(line)) return LyricsFormat.S2K
        if (sstHeader.matches(line)) streamHeader = true
        if (streamHeader && line.equals("[TITLES]", true)) return LyricsFormat.SSTS
        if (streamHeader && line.equals("[SCRIPT]", true)) return LyricsFormat.STREAM_SST
        if (sstsRow(raw) != null) return LyricsFormat.SSTS
    }
    return null
}

internal fun readWorkshopSubtitles(source: String, format: LyricsFormat): List<LyricLine> = when (format) {
    LyricsFormat.VSF -> source.lineSequence().mapNotNull { raw ->
        val (start, end, payload) = vsfRow.matchEntire(raw.trim())?.destructured ?: return@mapNotNull null
        workshopCue(workshopClock(start), workshopClock(end), payload.replace('|', '\n'))
    }.toList()
    LyricsFormat.SSTS -> source.lineSequence().mapNotNull(::sstsRow).toList()
    LyricsFormat.STREAM_SST -> readStreamSst(source)
    LyricsFormat.S2K -> readSasami(source)
    else -> emptyList()
}.sortedBy(LyricLine::timeMillis)

private fun workshopClock(source: String) = workshopTime.parse(source.replace(',', '.'))

private fun workshopCue(start: Long?, end: Long?, payload: String): LyricLine? {
    if (start == null || end != null && end <= start) return null
    val text = simpleStyle.replace(payload, "").trim()
    return text.takeIf { it.isNotBlank() }?.let { LyricLine(start, it, endMillis = end) }
}

private fun sstsRow(raw: String): LyricLine? {
    val fields = raw.split('\t', limit = 7)
    if (fields.size != 6 || fields[0].trim().toIntOrNull() == null) return null
    val begin = workshopClock(fields[2].trim()) ?: return null
    val end = workshopClock(fields[3].trim()) ?: return null
    return workshopCue(begin, end, fields[4].replace('~', '\n'))
}

private fun readStreamSst(source: String): List<LyricLine> = buildList {
    var script = false
    for (raw in source.lineSequence()) {
        if (raw.trim().equals("[SCRIPT]", true)) {
            script = true
            continue
        }
        if (!script) continue
        val fields = raw.split('\t', limit = 3)
        if (fields.size != 3) continue
        val begin = fields[0].trim().toLongOrNull()?.takeIf { it >= 0 } ?: continue
        val end = fields[1].trim().toLongOrNull() ?: continue
        val payload = fields[2].trim()
        val text = if (payload.startsWith("{\\rtf", true)) readStreamRtf(payload) else payload.replace('~', '\n')
        workshopCue(begin, end, text)?.let(::add)
    }
}

private val rtfHidden = Regex("""\{\\(?:fonttbl|colortbl|stylesheet|info)(?![a-z])""", RegexOption.IGNORE_CASE)
private val rtfControl = Regex("""\\([a-z]+)(-?\d{1,8})? ?""", RegexOption.IGNORE_CASE)
private val rtfHex = Regex("""\\'([0-9a-fA-F]{2})""")

/** Strip the legacy player's RTF formatting; no resources or objects are loaded. */
private fun readStreamRtf(payload: String): String = buildString {
    var index = 0
    var depth = 0
    var hidden = 0
    var fallback = 0
    while (index < payload.length) {
        val c = payload[index]
        when (c) {
            '{' -> {
                depth++
                if (hidden == 0 && (rtfHidden.matchAt(payload, index) != null ||
                        payload.startsWith("{\\*", index)
                )) hidden = depth
                index++
            }
            '}' -> {
                if (hidden == depth) hidden = 0
                depth--
                index++
            }
            '\\' -> {
                val hex = rtfHex.matchAt(payload, index)
                val word = if (hex == null) rtfControl.matchAt(payload, index) else null
                if (hex != null) {
                    index = hex.range.last + 1
                    if (hidden == 0) {
                        if (fallback > 0) fallback--
                        else append(byteArrayOf(hex.groupValues[1].toInt(16).toByte()).toString(Charset.forName("windows-1252")))
                    }
                } else if (word != null) {
                    index = word.range.last + 1
                    if (hidden == 0) when (word.groupValues[1].lowercase()) {
                        "par", "line" -> if (isNotEmpty() && last() != '\n') append('\n')
                        "tab" -> append('\t')
                        "u" -> word.groupValues[2].toIntOrNull()?.let { append(it.toChar()); fallback = 1 }
                    }
                } else {
                    val literal = payload.getOrNull(index + 1)
                    if (hidden == 0 && (literal == '\\' || literal == '{' || literal == '}')) {
                        if (fallback > 0) fallback-- else append(literal)
                    }
                    index += 2
                }
            }
            '~', '\r', '\n' -> index++ // Physical RTF wrapping; logical breaks are \par.
            else -> {
                if (hidden == 0) {
                    if (fallback > 0) fallback-- else append(c)
                }
                index++
            }
        }
    }
}

private fun readSasami(source: String): List<LyricLine> = buildList {
    var current: Long? = null
    val payload = mutableListOf<String>()
    fun finish(end: Long?) {
        workshopCue(current, end, payload.joinToString("\n"))?.let(::add)
        payload.clear()
    }
    for (raw in source.lineSequence()) {
        val line = raw.trim()
        val next = sasamiStart.matchEntire(line)?.groupValues?.get(1)?.toLong()
        if (next != null) {
            finish(next)
            current = next
        } else if (current != null && !line.startsWith(';') && !line.startsWith("//")) {
            payload += raw
        }
    }
    finish(null)
}
