package com.moriafly.universeplayer.lyrics

import kotlin.math.roundToLong

/** Read the editable Unicode lyric records in PowerKaraoke PK2 format v16.
 * Video/style/media data after the lyrics is deliberately not read or followed.
 */
internal fun decodePowerKaraokeLyrics(bytes: ByteArray, extension: String): String? {
    if (extension != "pk2" || bytes.size !in 34..(16 * 1024 * 1024)) return null
    if (bytes.pkInt(0) != 16) return null
    val count = bytes.pkInt(4)
    if (count !in 1..minOf(32_768, (bytes.size - 8) / 26)) return null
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
    repeat(count) {
        if (at > bytes.size - 26 || bytes.pkInt(at) != 32 || bytes[at + 4] != 0.toByte()) return null
        val timing = bytes.pkInt(at + 5)
        if (timing !in 0..1) return null
        val size = if (timing == 1) 38 else 26
        if (at > bytes.size - size || bytes.pkInt(at + size - 4) != 3) return null
        val codepoint = bytes.pkInt(at + size - 13)
        if (codepoint !in 1..0x10ffff || codepoint in 0xd800..0xdfff ||
            Character.isISOControl(codepoint) && codepoint !in 9..13
        ) return null
        val stamp = if (timing == 1) {
            Double.fromBits(
                (bytes.pkInt(at + 9).toLong() and 0xffffffffL) or (bytes.pkInt(at + 13).toLong() shl 32)
            ).takeIf { it.isFinite() && it in 0.0..604_800.0 }?.let { (it * 1_000).roundToLong() }
        } else null
        at += size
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
