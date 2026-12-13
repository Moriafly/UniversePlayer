package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import org.brotli.dec.BrotliInputStream

private const val FontBytes = 8 * 1024 * 1024
private const val FontExpansion = 16 * 1024 * 1024
private const val FontNameBytes = 256 * 1024
private val fontLyricPrefix = Regex("""(?i)^[ \t]*(?:x-)?(?:lyrics?|歌词|歌詞)[ \t]*[:=：][ \t]*""")

/**
 * OpenType name table lyrics projection. An explicit lyric label in name ID 10 (description)
 * or a private ID >= 256 is required; ordinary descriptions, font family and license text are not
 * lyrics. WOFF2 table data is decoded without loading fonts, rendering glyphs or reconstructing SFNT.
 * https://learn.microsoft.com/en-us/typography/opentype/spec/name
 * https://www.w3.org/TR/WOFF/
 * https://www.w3.org/TR/WOFF2/
 */
internal fun decodeFontLyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 12..FontBytes) return null
    val font = FontMetaBytes(bytes)
    val magic = font.tag()
    val table = when (extension) {
        "ttf", "otf" -> {
            if (magic !in setOf("\u0000\u0001\u0000\u0000", "OTTO", "true", "typ1")) return null
            fontNameSfnt(font)
        }
        "woff" -> if (magic == "wOFF") fontNameWoff(font) else null
        "woff2" -> if (magic == "wOF2") fontNameWoff2(font) else null
        else -> null
    } ?: return null
    return readFontNames(table)
}

private fun fontNameSfnt(reader: FontMetaBytes): ByteArray? {
    val count = reader.u16() ?: return null
    if (count !in 1..256 || !reader.skip(6)) return null
    var name: Pair<Int, Int>? = null
    repeat(count) {
        val tag = reader.tag() ?: return null
        if (!reader.skip(4)) return null
        val offset = reader.u32() ?: return null
        val size = reader.u32() ?: return null
        if (offset < 12 + 16L * count || size > reader.bytes.size - offset) return null
        if (tag == "name") {
            if (name != null || size !in 6L..FontNameBytes.toLong()) return null
            name = offset.toInt() to size.toInt()
        }
    }
    return name?.let { (offset, size) -> reader.bytes.copyOfRange(offset, offset + size) }
}

private fun fontNameWoff(reader: FontMetaBytes): ByteArray? {
    if (reader.tag() !in setOf("\u0000\u0001\u0000\u0000", "OTTO", "true", "typ1") ||
        reader.u32() != reader.bytes.size.toLong()) return null
    val count = reader.u16() ?: return null
    if (count !in 1..256 || reader.u16() != 0 ||
        reader.u32()?.let { it in 12L..FontExpansion.toLong() } != true || !reader.skip(24)) return null
    var result: ByteArray? = null
    repeat(count) {
        val tag = reader.tag() ?: return null
        val offset = reader.u32() ?: return null
        val packed = reader.u32() ?: return null
        val raw = reader.u32() ?: return null
        if (!reader.skip(4) || offset < 44 + 20L * count || offset % 4L != 0L ||
            packed > reader.bytes.size - offset || packed > raw || raw > FontExpansion) return null
        if (tag == "name") {
            if (result != null || raw !in 6L..FontNameBytes.toLong() || packed == 0L) return null
            val data = reader.bytes.copyOfRange(offset.toInt(), (offset + packed).toInt())
            result = if (packed == raw) data else inflateFontName(data, raw.toInt()) ?: return null
        }
    }
    return result
}

private fun fontNameWoff2(reader: FontMetaBytes): ByteArray? {
    if (reader.tag() !in setOf("\u0000\u0001\u0000\u0000", "OTTO", "true", "typ1") ||
        reader.u32() != reader.bytes.size.toLong()) return null
    val count = reader.u16() ?: return null
    if (count !in 1..256 || reader.u16() != 0 ||
        reader.u32()?.let { it in 12L..FontExpansion.toLong() } != true) return null
    val compressed = reader.u32()?.takeIf { it in 1L..FontBytes.toLong() } ?: return null
    if (!reader.skip(24)) return null
    var expanded = 0
    var nameAt = -1
    var nameLength = 0
    repeat(count) {
        val flags = reader.u8() ?: return null
        val index = flags and 63
        // Only name/glyf/loca need their mapped tag names for slicing the shared stream.
        val tag = when (index) {
            5 -> "name"
            10 -> "glyf"
            11 -> "loca"
            63 -> reader.tag() ?: return null
            else -> ""
        }
        val original = reader.base128()?.takeIf { it <= FontExpansion } ?: return null
        val version = flags ushr 6
        val transformed = if (tag == "glyf" || tag == "loca") version != 3 else version != 0
        val actual = if (transformed) reader.base128()?.takeIf { it <= FontExpansion } ?: return null else original
        if (tag == "loca" && transformed && actual != 0L) return null
        if (tag == "name") {
            if (nameAt >= 0 || transformed || actual !in 6L..FontNameBytes.toLong()) return null
            nameAt = expanded
            nameLength = actual.toInt()
        }
        if (actual > FontExpansion - expanded) return null
        expanded += actual.toInt()
    }
    if (nameAt < 0 || compressed > reader.left) return null
    val compressedData = ByteArrayInputStream(reader.bytes, reader.pos, compressed.toInt())
    return try {
        BrotliInputStream(compressedData).use { stream ->
            val out = ByteArray(nameLength)
            val buffer = ByteArray(8192)
            var position = 0
            while (position < expanded) {
                val n = stream.read(buffer, 0, minOf(buffer.size, expanded - position))
                if (n <= 0) return null
                val from = maxOf(position, nameAt)
                val to = minOf(position + n, nameAt + nameLength)
                if (from < to) buffer.copyInto(out, from - nameAt, from - position, to - position)
                position += n
            }
            out.takeIf { stream.read() == -1 }
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun inflateFontName(bytes: ByteArray, expected: Int): ByteArray? {
    val inf = Inflater()
    return try {
        inf.setInput(bytes)
        val output = ByteArray(expected + 1)
        var total = 0
        while (total < output.size && !inf.finished()) {
            val n = inf.inflate(output, total, output.size - total)
            if (n <= 0 && !inf.finished()) return null
            total += n
        }
        output.copyOf(expected).takeIf { total == expected && inf.finished() && inf.remaining == 0 }
    } catch (_: DataFormatException) {
        null
    } finally {
        inf.end()
    }
}

private fun readFontNames(table: ByteArray): String? {
    val r = FontMetaBytes(table)
    val format = r.u16()?.takeIf { it <= 1 } ?: return null
    val count = r.u16()?.takeIf { it in 1..4096 } ?: return null
    val storage = r.u16()?.takeIf { it in 6 + count * 12..table.size } ?: return null
    if (format == 1) {
        val lp = FontMetaBytes(table, 6 + count * 12)
        val langs = lp.u16()?.takeIf { it <= 1024 } ?: return null
        if (storage < 8 + count * 12 + langs * 4) return null
    }
    val candidates = LinkedHashSet<String>()
    repeat(count) {
        val platform = r.u16() ?: return null
        val encoding = r.u16() ?: return null
        r.u16() ?: return null // language ID; preserve one distinct text, not duplicate aliases
        val id = r.u16() ?: return null
        val length = r.u16() ?: return null
        val offset = r.u16() ?: return null
        if (id != 10 && id < 256 || length !in 1..16_384 ||
            storage + offset > table.size || length > table.size - storage - offset) return@repeat
        val charset = when {
            platform == 0 || platform == 3 && encoding in setOf(0, 1, 10) -> Charsets.UTF_16BE
            platform == 1 && encoding == 0 -> runCatching { Charset.forName("x-MacRoman") }.getOrNull() ?: return@repeat
            else -> return@repeat
        }
        val text = try {
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(table, storage + offset, length)).toString()
        } catch (_: CharacterCodingException) { return@repeat }
        val value = text.removePrefix("\uFEFF").trim()
        val prefix = fontLyricPrefix.find(value) ?: return@repeat
        val lyrics = value.substring(prefix.range.last + 1).trim()
        if (lyrics.isNotBlank() && lyrics.none { it < ' ' && it != '\n' && it != '\r' && it != '\t' } &&
            canSaveLyrics(lyrics) && candidates.size < 16) candidates += lyrics
    }
    // Localized identical metadata is common. Prefer the first distinct authored payload.
    return candidates.firstOrNull()
}

private class FontMetaBytes(val bytes: ByteArray, var pos: Int = 0) {
    val left: Int get() = bytes.size - pos
    fun skip(n: Int): Boolean = if (n !in 0..left) false else { pos += n; true }
    fun u8(): Int? = if (left < 1) null else bytes[pos++].toInt() and 255
    fun u16(): Int? {
        if (left < 2) return null
        return (u8()!! shl 8) or u8()!!
    }
    fun u32(): Long? {
        if (left < 4) return null
        return (u16()!!.toLong() shl 16) or u16()!!.toLong()
    }
    fun tag(): String? {
        if (left < 4) return null
        val text = String(bytes, pos, 4, Charsets.ISO_8859_1)
        pos += 4
        return text
    }
    fun base128(): Long? {
        var value = 0L
        repeat(5) { i ->
            val b = u8() ?: return null
            if (i == 0 && b == 0x80) return null
            value = (value shl 7) or (b and 127).toLong()
            if (value > 0xFFFFFFFFL) return null
            if (b and 0x80 == 0) return value
        }
        return null
    }
}
