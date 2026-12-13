package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

private const val zrceMarker = "[zrce:1]"
private const val maxZrceBytes = 1_048_576
private val zrceWordLine = Regex("""^\[[0-9]{1,12},[0-9]{1,12}]<[0-9]{1,12},[0-9]{1,12},[0-9]+>""")

// Fixed bytes of the local Changba .zrce wrapper, verified with the interoperability fixture:
// https://github.com/Liumyleo/changba_zrce2lrc/tree/9c44daafb60c0581ce52688639c8178eb74e8cbb/zrce
private val zrceMask = byteArrayOf(
    0xce.toByte(), 0xd3.toByte(), 0x6e, 0x69, 0x40, 0x5a, 0x61, 0x77,
    0x5e, 0x32, 0x74, 0x47, 0x51, 0x36, 0xa5.toByte(), 0xbc.toByte(),
)

/** Decode a user-selected local .zrce file. This wrapper has no fixed magic header. */
fun decodeBinaryZrce(bytes: ByteArray): String? {
    if (bytes.isEmpty() || bytes.size > maxZrceBytes) return null
    val plain = ByteArray(bytes.size) { i -> (bytes[i].toInt() xor zrceMask[i % zrceMask.size].toInt()).toByte() }
    val source = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain)).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        return null
    }
    if ('\u0000' in source || !source.lineSequence().any { zrceWordLine.containsMatchIn(it.trimStart()) }) return null
    if (readPlatformLyrics(source, LyricsFormat.KRC).none { it.words.isNotEmpty() }) return null
    // The native decoded timing grammar matches KRC; remember the import family in the editor source.
    return "$zrceMarker\n$source"
}

internal fun detectZrce(source: String): Boolean =
    source.lineSequence().firstOrNull { it.isNotBlank() }?.trim() == zrceMarker

internal fun readZrce(source: String): List<LyricLine> = readPlatformLyrics(source, LyricsFormat.KRC)
