package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.Locale

private const val gsiSize = 1024
private const val ttiSize = 128

// EBU Tech 3264 (https://tech.ebu.ch/docs/tech/tech3264.pdf): GSI bytes 3..10 identify the frame rate; never guess from the extension.
internal fun hasEbuStlHeader(bytes: ByteArray): Boolean = bytes.size >= 11 &&
    ascii(bytes, 3, 8) in setOf("STL25.01", "STL30.01")

private fun ascii(bytes: ByteArray, start: Int, count: Int) =
    bytes.copyOfRange(start, start + count).toString(Charsets.US_ASCII)

private fun ByteArray.u(index: Int) = this[index].toInt() and 255

/** Decode a Tech 3264 file into SRT so the existing text editor retains cue times and line breaks. */
internal fun decodeEbuStl(bytes: ByteArray): String? {
    if (!hasEbuStlHeader(bytes) || bytes.size < gsiSize + ttiSize ||
        bytes.size > 1_048_576 || (bytes.size - gsiSize) % ttiSize != 0) return null
    val rate = if (ascii(bytes, 3, 8) == "STL25.01") 25 else 30
    if (bytes.u(11) != '0'.code) return null // in-vision text only, not teletext presentation
    val table = ascii(bytes, 12, 2)
    val charset = when (table) {
        "00" -> null // ISO 6937 needs separate combining-accent decoding.
        "01", "02", "03", "04" -> Charset.forName("ISO-8859-${table.toInt() + 4}")
        else -> return null
    }
    fun frame(h: Int, m: Int, s: Int, f: Int): Long? =
        if (h !in 0..23 || m !in 0..59 || s !in 0..59 || f !in 0 until rate) null
        else ((h * 60L + m) * 60 + s) * rate + f
    val base = if (bytes.u(255) == '1'.code) {
        val code = ascii(bytes, 256, 8)
        if (!code.all { it in '0'..'9' }) return null
        val (h, m, s, f) = code.chunked(2).map(String::toInt)
        frame(h, m, s, f) ?: return null
    } else return null // TCS=0 explicitly says that timecodes are not intended for use.
    fun timeAt(i: Int): Long? = frame(bytes.u(i), bytes.u(i + 1), bytes.u(i + 2), bytes.u(i + 3))
    fun srtTime(frame: Long): String {
        val ms = frame * 1000 / rate
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    val cues = mutableListOf<Triple<Long, Long, String>>()
    val text = StringBuilder()
    var pendingId: Int? = null
    var start = 0L
    var end = 0L
    var expectedExtension = 0
    var comment = false
    for (i in gsiSize until bytes.size step ttiSize) {
        val extension = bytes.u(i + 3)
        if (extension == 0xfe) continue // reserved user data may appear anywhere in the group
        if (extension in 0xf0..0xfd) return null
        val id = bytes.u(i) * 65536 + bytes.u(i + 2) * 256 + bytes.u(i + 1)
        if (pendingId == null) {
            pendingId = id
            expectedExtension = 0
            // CS, TCI, TCO, VP, JC and CF are only meaningful in the first TTI block.
            comment = bytes.u(i + 15) != 0
            if (!comment) {
                if (bytes.u(i + 4) != 0) return null // cumulative sets require screen compositing
                start = (timeAt(i + 5) ?: return null) - base
                // TCO is the final visible frame; SRT uses an exclusive cue end.
                end = (timeAt(i + 9) ?: return null) - base + 1
            }
        }
        if (pendingId != id || extension != 0xff && extension != expectedExtension++) return null
        if (!comment) text.append(decodeEbuField(bytes, i + 16, i + ttiSize, charset) ?: return null)
        if (extension == 0xff) {
            val caption = text.lineSequence().filter(String::isNotBlank).joinToString("\n").trim()
            if (start >= 0 && end > start && caption.isNotEmpty()) cues += Triple(start, end, caption)
            pendingId = null
            text.clear()
        }
    }
    if (pendingId != null || cues.isEmpty()) return null
    return cues.sortedBy { it.first }.mapIndexed { n, (a, b, caption) ->
        "${n + 1}\n${srtTime(a)} --> ${srtTime(b)}\n$caption"
    }.joinToString("\n\n")
}

private val iso6937High =
    " ¡¢£\u0000¥\u0000§¤‘“«←↑→↓°±²³×µ¶·÷’”»¼½¾¿" +
        "\u0000".repeat(16) + "—¹®©™♪¬¦\u0000\u0000\u0000\u0000⅛⅜⅝⅞ΩÆÐªĦ\u0000ĲĿŁØŒºÞŦŊŉĸæđðħıĳŀłøœßþŧŋ­"
private val iso6937Accents = "\u0300\u0301\u0302\u0303\u0304\u0306\u0307\u0308\u0000\u030A\u0327\u0000\u030B\u0328\u030C"

private fun decodeEbuField(bytes: ByteArray, from: Int, to: Int, charset: Charset?): String? = buildString {
    var i = from
    while (i < to) when (val b = bytes.u(i++)) {
        0x8f -> break
        0x8a -> append('\n')
        in 0..0x1f, in 0x80..0x9f -> Unit // teletext styles, in-vision emphasis and box codes
        in 0x20..0x7e -> append(b.toChar())
        else -> if (charset != null) {
            val decoded = runCatching { charset.newDecoder().decode(ByteBuffer.wrap(byteArrayOf(b.toByte()))).toString() }
                .getOrNull() ?: return null
            append(decoded)
        } else if (b in 0xc1..0xcf && i < to) {
            val accent = iso6937Accents[b - 0xc1]
            val next = bytes.u(i++)
            if (accent == '\u0000' || next !in 0x20..0x7e) return null
            append(Normalizer.normalize(next.toChar().toString() + accent, Normalizer.Form.NFC))
        } else {
            val c = iso6937High.getOrNull(b - 0xa0) ?: return null
            if (c == '\u0000') return null
            append(c)
        }
    }
}
