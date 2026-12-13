package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private val extremeKey = intArrayOf(0xAF, 0xF2, 0x4C, 0x9C, 0xE9, 0xEA, 0x99, 0x43)
private const val ExtremeLyricLimit = 256 * 1024

/**
 * eXtreme Karaoke EMK/SFDS. Imports the NCN lyric member, not MIDI or cursor data.
 * Default masking bytes and native fixture: RustyKaraoke/karalib, emk-rs/emk-spec.md (MIT).
 * https://github.com/RustyKaraoke/karalib/tree/7644f8232f76eabadddb32ed7694e2a20d99e702/crates/emk-rs
 * Other masks and CUR timing projection are intentionally not supported.
 */
internal fun decodeExtremeKaraokeLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 50..(4 * 1024 * 1024)) return null
    val magic = ".SFDS"
    val masked = when {
        magic.indices.all { (bytes[it].toInt() and 255) == magic[it].code } -> false
        magic.indices.all { (bytes[it].toInt() and 255) xor extremeKey[it] == magic[it].code } -> true
        else -> return null
    }
    fun read(offset: Int): Int =
        (bytes[offset].toInt() and 255) xor (if (masked) extremeKey[offset % extremeKey.size] else 0)
    fun headerPointer(offset: Int): Int? {
        if ((offset + 4 until offset + 8).any { read(it) != 0 }) return null
        val address = (0..3).fold(0L) { value, i -> value + (read(offset + i).toLong() shl (8 * i)) }
        return address.takeIf { it in 50L..bytes.size.toLong() }?.toInt()
    }
    val directoryStart = headerPointer(0x22) ?: return null
    val directoryEnd = headerPointer(0x2A)?.takeIf { it > directoryStart && it - directoryStart <= 16_384 }
        ?: return null
    var pointer = directoryStart
    var lyricsStart = 0
    var lyricsEnd = 0
    var declaredLength = 0
    var entries = 0
    val seen = HashSet<String>()
    fun next(): Int = if (pointer < directoryEnd) read(pointer++) else -1
    fun number(type: Int = next()): Long? {
        val size = when (type) { 2 -> 1; 3 -> 2; 4 -> 4; else -> return null }
        if (directoryEnd - pointer < size) return null
        return (0 until size).fold(0L) { value, i -> value + (next().toLong() shl (8 * i)) }
    }
    fun string(): String? {
        if (next() != 6) return null
        val size = next()
        if (size < 0 || size > directoryEnd - pointer) return null
        return buildString(size) { repeat(size) { append(next().toChar()) } }
    }
    while (pointer < directoryEnd) {
        if (++entries > 32 || "SFDS".any { next() != it.code }) return null
        val name = string()?.takeIf { it.isNotEmpty() && seen.add(it) } ?: return null
        val size = number() ?: return null
        if (next() != 2 || next() < 0) return null
        val start = number()?.takeIf { it in 50L until directoryStart.toLong() } ?: return null
        val end = number()?.takeIf { it > start && it <= directoryStart } ?: return null
        repeat(2) {
            if (next() != 2 || next() < 0) return null
        }
        if (directoryEnd - pointer < 16) return null
        pointer += 16
        string() ?: return null
        if (next() != 2 || next() < 0) return null
        if (name == "LYRIC_DATA") {
            if (size !in 1L..ExtremeLyricLimit || end - start > ExtremeLyricLimit) return null
            lyricsStart = start.toInt()
            lyricsEnd = end.toInt()
            declaredLength = size.toInt()
        }
    }
    if (declaredLength == 0) return null
    val packed = ByteArray(lyricsEnd - lyricsStart) { read(lyricsStart + it).toByte() }
    val plain = ByteArray(declaredLength + 1)
    val inflater = Inflater()
    try {
        inflater.setInput(packed)
        var count = 0
        while (!inflater.finished() && count < plain.size) {
            val copied = inflater.inflate(plain, count, plain.size - count)
            if (copied <= 0 && !inflater.finished()) return null
            count += copied
        }
        if (!inflater.finished() || count != declaredLength || inflater.remaining != 0) return null
    } catch (_: DataFormatException) {
        return null
    } finally {
        inflater.end()
    }
    return ncnLyricText(plain, declaredLength)
}

private fun ncnLyricText(raw: ByteArray, length: Int): String? {
    val text = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw, 0, length)).toString()
    } catch (_: CharacterCodingException) {
        // Legacy NCN files use the Windows Thai extension of TIS-620.
        val punctuation = mapOf(0x80 to '€', 0x85 to '…', 0x91 to '‘', 0x92 to '’', 0x93 to '“',
            0x94 to '”', 0x95 to '•', 0x96 to '–', 0x97 to '—', 0xA0 to '\u00a0')
        buildString(length) {
            for (i in 0 until length) {
                when (val octet = raw[i].toInt() and 255) {
                    in 0..127 -> append(octet.toChar())
                    in 0xA1..0xDA, in 0xDF..0xFB -> append((0x0E00 + octet - 0xA0).toChar())
                    else -> append(punctuation[octet] ?: return null)
                }
            }
        }
    }
    val rows = text.trimEnd('\u0000', '\u001A').lines()
    if (rows.size < 5 || rows.size > 10_000 || rows[0].isBlank() || rows[3].isNotBlank()) return null
    val result = rows.drop(4).joinToString("\n").trim()
    return result.takeIf { it.isNotBlank() && it.none { ch -> ch < ' ' && ch != '\t' && ch != '\n' } }
}
