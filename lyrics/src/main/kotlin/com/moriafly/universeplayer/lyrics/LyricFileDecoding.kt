package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException

private const val MAX_LYRIC_BYTES = 1_048_576
private val legacyChineseLyrics = setOf("ksc", "trc", "qrc", "lrc", "lrcx")

/** Convert a local lyric file into the source text used by the editor and player. */
fun decodeLyricFile(bytes: ByteArray, fileName: String? = null): String? {
    if (bytes.isEmpty() || bytes.size > MAX_LYRIC_BYTES) return null
    if (hasBinaryKrcHeader(bytes)) return decodeBinaryKrc(bytes)?.takeIf(::validLyricSource)
    if (hasBinaryQrcHeader(bytes)) return decodeBinaryQrc(bytes)?.takeIf(::validLyricSource)
    val extension = fileName?.substringAfterLast('.', "")?.lowercase()
    if (extension == "hrc" && hasZlibHeader(bytes)) {
        return readHrcFile(bytes)?.takeIf(::validLyricSource)
    }

    val utf16 = bytes.size >= 2 && (
        (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) ||
            (bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte())
        )
    val unicode = strictDecode(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8)
    unicode?.removePrefix("\uFEFF")?.takeIf(::validLyricSource)?.let { return it }
    if (!utf16 && extension == "mrc" && bytes.size % 2 == 0) {
        strictDecode(bytes, Charsets.UTF_16LE)?.takeIf { text ->
            validLyricSource(text) && lyricsFormat(text) in setOf(LyricsFormat.MRC, LyricsFormat.QRC)
        }?.let { return it }
    }
    if (utf16 || unicode != null || extension !in legacyChineseLyrics) return null
    val legacy = strictDecode(bytes, Charset.forName("GB18030")) ?: return null
    return legacy.takeIf { validLyricSource(it) && lyricsFormat(it) != LyricsFormat.TEXT }
}

private fun validLyricSource(text: String): Boolean =
    text.isNotBlank() && '\u0000' !in text && text.toByteArray(Charsets.UTF_8).size <= MAX_LYRIC_BYTES

private fun strictDecode(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}

private fun hasZlibHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 2) return false
    val first = bytes[0].toInt() and 0xff
    val second = bytes[1].toInt() and 0xff
    return first and 0x0f == 8 && first ushr 4 <= 7 && (first * 256 + second) % 31 == 0
}
