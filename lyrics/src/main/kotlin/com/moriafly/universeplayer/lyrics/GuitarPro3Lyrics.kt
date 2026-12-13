package com.moriafly.universeplayer.lyrics

import java.nio.charset.Charset

/**
 * Guitar Pro 3 predates dedicated lyrics. Read its beat-attached text only from an
 * explicitly named vocal/lyrics track, or when the individual beat has a Lyrics: prefix.
 * Track annotations, chord labels, song credits and section names are not lyrics.
 */
internal fun decodeGuitarPro3Lyrics(bytes: ByteArray): String? {
    if (bytes.size !in 31..8 * 1024 * 1024) return null
    return try {
        Gp3LyricsReader(bytes).parse()
    } catch (_: IllegalArgumentException) {
        null
    }
}

private class Gp3LyricsReader(private val bytes: ByteArray) {
    private var offset = 0
    private val charset = Charset.forName("windows-1252")

    private fun skip(count: Int) {
        require(count in 0..bytes.size - offset)
        offset += count
    }

    private fun u8(): Int {
        skip(1)
        return bytes[offset - 1].toInt() and 255
    }

    private fun i32(): Int = u8() or (u8() shl 8) or (u8() shl 16) or (u8() shl 24)

    private fun fixedText(width: Int): String {
        val length = u8()
        require(length <= width)
        val start = offset
        skip(width)
        return String(bytes, start, length, charset)
    }

    private fun variableText(read: Boolean = false): String {
        val width = i32()
        require(width in 1..65536)
        val length = u8()
        require(length <= width - 1)
        val start = offset
        skip(width - 1)
        return if (read) String(bytes, start, length, charset) else ""
    }

    fun parse(): String? {
        if (fixedText(30) != "FICHIER GUITAR PRO v3.00") return null
        repeat(8) { variableText() }
        repeat(i32().also { require(it in 0..4096) }) { variableText() }
        skip(9 + 64 * 12)
        val measures = i32().also { require(it in 1..8192) }
        val tracks = i32().also { require(it in 1..64 && measures * it <= 100_000) }
        repeat(measures) {
            val flags = u8()
            skip(Integer.bitCount(flags and 0x1b))
            if (flags and 0x20 != 0) {
                variableText()
                skip(4)
            }
            if (flags and 0x40 != 0) skip(2)
        }
        val names = ArrayList<Boolean>(tracks)
        val strings = IntArray(tracks)
        repeat(tracks) { i ->
            u8()
            names += VOCAL_TRACK.containsMatchIn(fixedText(40).trim())
            strings[i] = i32().also { require(it in 0..7) }
            skip(7 * 4 + 6 * 4)
        }
        val trackLyrics = Array(tracks) { ArrayList<String>() }
        var budget = 300_000
        var textBudget = 256 * 1024
        repeat(measures) {
            repeat(tracks) { track ->
                val beats = i32().also { require(it in 0..minOf(4096, budget)) }
                budget -= beats
                repeat(beats) {
                    val flags = u8()
                    if (flags and 0x40 != 0) skip(1)
                    skip(1)
                    if (flags and 0x20 != 0) skip(4)
                    if (flags and 0x02 != 0) chord()
                    if (flags and 0x04 != 0) {
                        val raw = variableText(read = true).trim()
                        val prefix = LYRIC_PREFIX.find(raw)
                        val lyric = when {
                            prefix != null -> raw.substring(prefix.range.last + 1).trim()
                            names[track] -> raw
                            else -> ""
                        }
                        if (lyric.isNotEmpty() && textBudget >= lyric.length) {
                            trackLyrics[track] += lyric
                            textBudget -= lyric.length
                        }
                    }
                    if (flags and 0x08 != 0) beatEffects()
                    if (flags and 0x10 != 0) mixChange()
                    val mask = u8() and 0x7f
                    for (string in 1..strings[track]) {
                        if (mask and (1 shl (7 - string)) != 0) note()
                    }
                }
            }
        }
        return trackLyrics.firstOrNull(List<String>::isNotEmpty)?.joinToString("\n")
    }

    private fun chord() {
        if (u8() == 0) {
            variableText()
            if (i32() != 0) skip(6 * 4)
        } else {
            // Sharp/root/type/extension/bass/tonality, add, fixed name,
            // alterations, fret/string positions, barres, omission flags, padding.
            skip(22 + 23 + 16 + 24 + 28 + 8)
        }
    }

    private fun beatEffects() {
        val flags = u8()
        if (flags and 0x20 != 0) skip(5)
        if (flags and 0x40 != 0) skip(2)
    }

    private fun mixChange() {
        skip(1) // Instrument changes have no transition duration.
        val durations = (0 until 6).count { u8() < 128 } + if (i32() >= 0) 1 else 0
        skip(durations)
    }

    private fun note() {
        val flags = u8()
        if (flags and 0x20 != 0) skip(2)
        if (flags and 0x01 != 0) skip(2)
        if (flags and 0x10 != 0) skip(1)
        if (flags and 0x80 != 0) skip(2)
        if (flags and 0x08 != 0) {
            val effects = u8()
            if (effects and 1 != 0) {
                skip(5)
                val points = i32().also { require(it in 0..4096) }
                skip(points * 9)
            }
            if (effects and 0x10 != 0) skip(4)
        }
    }

    companion object {
        private val VOCAL_TRACK = Regex(
            "^(?:(?:lead|back(?:ing)?|main)\\s+)?(?:vocal(?:s)?|lyrics?|singer|主唱|人声|歌词)(?:\\s+\\d+)?$",
            RegexOption.IGNORE_CASE,
        )
        private val LYRIC_PREFIX = Regex("^(?:\\[lyrics?]|lyrics?\\s*:|歌词[：:])\\s*", RegexOption.IGNORE_CASE)
    }
}
