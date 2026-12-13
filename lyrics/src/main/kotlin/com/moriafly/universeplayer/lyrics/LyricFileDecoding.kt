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
    if (hasEbuStlHeader(bytes)) return decodeEbuStl(bytes)?.takeIf(::validLyricSource)
    val extension = fileName?.substringAfterLast('.', "")?.lowercase()
    if (extension == "zrce") {
        decodeBinaryZrce(bytes)?.takeIf(::validLyricSource)?.let { return it }
    }
    if (isBitmapSubtitle(bytes, extension)) return null
    if (extension == "hrc" && hasZlibHeader(bytes)) {
        return readHrcFile(bytes)?.takeIf(::validLyricSource)
    }

    val utf16 = bytes.size >= 2 && (
        (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) ||
            (bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte())
        )
    val unicode = strictDecode(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8)
    unicode?.removePrefix("\uFEFF")?.takeIf(::validLyricSource)?.let {
        if (it.trimStart().startsWith("# VobSub index file", ignoreCase = true)) return null
        // .js means JACOsub here, never a JavaScript program or JSONP wrapper.
        if (extension == "js" && lyricsFormat(it) != LyricsFormat.JSS) return null
        if (extension == "mpl" && lyricsFormat(it) != LyricsFormat.MPL2) {
            return readUntimedMpl(it)?.takeIf(::validLyricSource)
        }
        if (extension == "zrce" && lyricsFormat(it) != LyricsFormat.ZRCE) return null
        return it
    }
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


private fun isBitmapSubtitle(bytes: ByteArray, extension: String?): Boolean {
    // .idx stores VobSub offsets, not lyric text; paired .sub may be bitmap or text.
    if (extension == "idx" || extension == "sup") return true
    if (extension != "sub" || bytes.size < 4) return false
    return bytes[0] == 0.toByte() && bytes[1] == 0.toByte() &&
        bytes[2] == 1.toByte() && bytes[3] == 0xba.toByte()
}

// MPlayer 1 stores video frame numbers, but does not declare a frame rate.
private val mplayerFrameRow = Regex("""^(\d+),(\d+),\d+,(.+)$""")

private fun readUntimedMpl(source: String): String? {
    val text = mutableListOf<String>()
    for (raw in source.lineSequence()) {
        if (raw.isBlank()) continue
        val row = mplayerFrameRow.matchEntire(raw.trim()) ?: return null
        val start = row.groupValues[1].toLongOrNull() ?: return null
        val end = row.groupValues[2].toLongOrNull() ?: return null
        if (end < start) return null
        text += row.groupValues[3].replace('|', '\n')
    }
    return text.joinToString("\n").takeIf(String::isNotBlank)
}
