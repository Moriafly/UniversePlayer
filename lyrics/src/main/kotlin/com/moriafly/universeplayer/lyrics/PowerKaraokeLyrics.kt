package com.moriafly.universeplayer.lyrics

import kotlin.math.roundToLong

/** Read the editable Unicode lyric records in PowerKaraoke PK2 v11/v16 and PKD v8.
 * Video/style/media data after the lyrics is deliberately not read or followed.
 */
internal fun decodePowerKaraokeLyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 30..(16 * 1024 * 1024)) return null
    val version = bytes.pkInt(0)
    when (extension) {
        "pk2" -> if (version != 11 && version != 16) return null
        "pkd" -> if (version != 8) return null
        else -> return null
    }
    val count = bytes.pkInt(4)
    if (count !in 1..minOf(32_768, (bytes.size - 8) / 22)) return null
    val lines = mutableListOf<LyricLine>()
    val text = StringBuilder()
    var lineStart: Long? = null
    var at = 8
    fun closeLine(end: Long?) {
        val lyric = text.toString().trim()
        if (lyric.isNotEmpty()) {
            val start = lineStart ?: -1L
            lines += LyricLine(timeMillis = start, text = lyric, endMillis = end?.takeIf { start >= 0 && it > start })
        }
        text.setLength(0)
        lineStart = null
    }
    for (record in 0 until count) {
        if (at > bytes.size - 22 || bytes[at + 4] != 0.toByte()) return null
        val first = bytes.pkInt(at)
        val timing = bytes.pkInt(at + 5)
        if (timing !in 0..1) return null
        val fields = if (timing == 1) 25 else 13
        if (at > bytes.size - fields - 9) return null
        val codepoint = bytes.pkInt(at + fields)
        val stamp = if (timing == 1) {
            Double.fromBits(
                (bytes.pkInt(at + 9).toLong() and 0xffffffffL) or (bytes.pkInt(at + 13).toLong() shl 32)
            ).takeIf { it.isFinite() && it in 0.0..604_800.0 }?.let { (it * 1_000).roundToLong() }
        } else null
        val recognizedEvent = first == 0x120 && (version == 8 || version == 11)
        val recordText = if (recognizedEvent) {
            // A known legacy graphics-event record ends in a space placeholder. Read that
            // fixed record boundary, but do not import embedded graphics or referenced paths.
            val placeholder = at + fields + 1044
            if (placeholder > bytes.size - 9 ||
                codepoint != (if (version == 8) 10 else 12) ||
                bytes[at + fields + 13] != 4.toByte() ||
                bytes[at + fields + 14] != 0.toByte() ||
                bytes[at + fields + 15] != 0.toByte() ||
                bytes.pkInt(placeholder) != 32
            ) return null
            placeholder
        } else {
            if (first != 32 && (version == 16 || first != codepoint)) return null
            at + fields
        }
        val ansi = bytes[recordText + 8].toInt()
        if (ansi !in 0..1) return null
        val end = recordText + 9 + ansi
        val tail = if (version == 8) 0 else 4
        if (end > bytes.size - tail || (tail != 0 && bytes.pkInt(end) != 3)) return null
        at = end + tail
        if (recognizedEvent) {
            if (version == 8) closeLine(stamp)
            continue
        }
        if (codepoint !in 1..0x10ffff || codepoint in 0xd800..0xdfff ||
            Character.isISOControl(codepoint) && codepoint !in 9..13
        ) return null
        when (codepoint) {
            10, 13 -> closeLine(stamp)
            9, 95 -> text.append(' ') // default display of tab and PowerKaraoke hard space
            else -> {
                if (text.length >= 8_192) return null
                if (!Character.isWhitespace(codepoint) && lineStart == null) lineStart = stamp
                // The user's configured syllable separator is in the style data; preserve it
                // verbatim rather than removing punctuation based on arbitrary guesses.
                text.appendCodePoint(codepoint)
            }
        }
    }
    closeLine(null)
    return karaokeImportSource(lines)
}

private fun ByteArray.pkInt(at: Int): Int =
    (this[at].toInt() and 255) or ((this[at + 1].toInt() and 255) shl 8) or
        ((this[at + 2].toInt() and 255) shl 16) or (this[at + 3].toInt() shl 24)
