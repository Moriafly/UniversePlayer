package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

private const val BINARY_LYRIC_LIMIT = 1_048_576
private const val BINARY_FILE_LIMIT = 24 * 1024 * 1024
private val lyricResourceNames = setOf("LYRICS", "LYRIC", "LYRICS.TXT", "LYRICS.LRC", "LYRICS.SRT", "LYRICS.TTML", "LYRICS.SPL")
private val elfLyricSections = setOf(".lyrics", ".lyric", ".lyrics.lrc", ".lyrics.srt", ".lyrics.ttml", ".lyrics.spl", ".lyrics.txt")
private val elfLyricNotes = setOf(".note.lyrics", ".note.lyric")

/** File-format metadata only. No loader, disassembly, execution, resource expansion or string scanning. */
internal fun decodeExecutableLyricMetadata(bytes: ByteArray, extension: String): String? = try {
    if (bytes.size !in 52..BINARY_FILE_LIMIT) null else {
        val field = when (extension.lowercase(Locale.ROOT).removePrefix(".")) {
            "exe", "dll" -> PeLyricResource(bytes).find()
            "so", "elf" -> ElfLyricMetadata(bytes).find()
            else -> null
        }
        field?.let(::utfLyricMetadata)
    }
} catch (_: IllegalArgumentException) {
    null
}

private fun utfLyricMetadata(bytes: ByteArray): String? {
    if (bytes.isEmpty()) return null
    val first = bytes.first().toInt() and 255
    val second = bytes.getOrNull(1)?.toInt()?.and(255)
    val bom = if ((first == 255 && second == 254) || (first == 254 && second == 255)) Charsets.UTF_16 else null
    // A resource may be emitted as a NUL-terminated UTF-16 string without a BOM.
    val hint = if (bom == null && bytes.size >= 8 && bytes.size % 2 == 0) {
        val pairs = minOf(bytes.size / 2, 32)
        val le = (0 until pairs).count { bytes[it * 2 + 1] == 0.toByte() }
        val be = (0 until pairs).count { bytes[it * 2] == 0.toByte() }
        when {
            le >= pairs * 3 / 4 && be <= pairs / 4 -> Charsets.UTF_16LE
            be >= pairs * 3 / 4 && le <= pairs / 4 -> Charsets.UTF_16BE
            else -> null
        }
    } else null
    fun decode(charset: Charset): String? = try {
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
    val text = decode(bom ?: hint ?: Charsets.UTF_8)?.removePrefix("\uFEFF")?.trimEnd('\u0000') ?: return null
    if (text.isBlank() || text.any { (it.isISOControl() && it !in "\r\n\t") || it == '\uFFFE' || it == '\uFFFF' }) return null
    return text
}

private class BinaryLyricView(val bytes: ByteArray, order: ByteOrder) {
    private val buffer = ByteBuffer.wrap(bytes).order(order)
    fun bounds(offset: Long, length: Long): Boolean =
        offset in 0..bytes.size.toLong() && length in 0..bytes.size.toLong() - offset
    fun span(offset: Long, length: Long): Int {
        require(bounds(offset, length))
        return offset.toInt()
    }
    fun u8(offset: Long) = bytes[span(offset, 1)].toInt() and 255
    fun u16(offset: Long) = buffer.getShort(span(offset, 2)).toInt() and 65535
    fun u32(offset: Long) = buffer.getInt(span(offset, 4)).toLong() and 0xffffffffL
    fun u64(offset: Long) = buffer.getLong(span(offset, 8)).also { require(it >= 0) }
    fun isMagic(offset: Long, signature: String): Boolean =
        bounds(offset, signature.length.toLong()) && signature.indices.all { u8(offset + it) == signature[it].code }
    fun read(offset: Long, length: Long): ByteArray {
        val pos = span(offset, length)
        return bytes.copyOfRange(pos, pos + length.toInt())
    }
}

private data class PeLyricSection(val rva: Long, val virtualSize: Long, val raw: Long, val length: Long)
private data class PeLyricEntry(val name: String?, val id: Long?, val at: Long, val directory: Boolean)
private class PeLyricResource(bytes: ByteArray) {
    private val source = BinaryLyricView(bytes, ByteOrder.LITTLE_ENDIAN)
    private val sections: List<PeLyricSection>
    private val root: Long
    private val extent: Long
    private var scannedEntries = 0

    init {
        require(source.isMagic(0, "MZ"))
        val pe = source.u32(60)
        require(pe >= 64 && source.isMagic(pe, "PE\u0000\u0000"))
        val count = source.u16(pe + 6)
        val optionalLength = source.u16(pe + 20)
        val optional = pe + 24
        require(count in 1..96 && source.bounds(optional, optionalLength.toLong()))
        val directoryOffset = when (source.u16(optional)) {
            0x10b -> 96
            0x20b -> 112
            else -> invalidBinaryLyric()
        }
        require(optionalLength >= directoryOffset + 24 && source.u32(optional + directoryOffset - 4) >= 3)
        val rva = source.u32(optional + directoryOffset + 16)
        extent = source.u32(optional + directoryOffset + 20)
        require(rva > 0 && extent in 16..source.bytes.size.toLong())
        val table = optional + optionalLength
        require(source.bounds(table, count * 40L))
        sections = List(count) { i ->
            val at = table + i * 40L
            PeLyricSection(source.u32(at + 12), source.u32(at + 8), source.u32(at + 20), source.u32(at + 16))
        }
        root = toFileOffset(rva, extent)
    }

    private fun toFileOffset(rva: Long, length: Long): Long {
        val found = sections.singleOrNull {
            val within = rva - it.rva
            within in 0..it.length && length <= it.length - within &&
                within < maxOf(it.virtualSize, it.length) && source.bounds(it.raw + within, length)
        } ?: invalidBinaryLyric()
        return found.raw + (rva - found.rva)
    }

    private fun relative(offset: Long, size: Long): Long {
        require(offset in 0..extent && size in 0..extent - offset)
        return root + offset
    }

    private fun name(offset: Long): String? {
        val length = source.u16(relative(offset, 2))
        if (length !in 1..64) return null
        return String(source.read(relative(offset + 2, length * 2L), length * 2L), Charsets.UTF_16LE)
            .uppercase(Locale.ROOT)
    }

    private fun entries(offset: Long): List<PeLyricEntry> {
        val first = relative(offset, 16)
        val named = source.u16(first + 12)
        val ids = source.u16(first + 14)
        val count = named + ids
        require(count <= 1024 && count <= 8192 - scannedEntries)
        scannedEntries += count
        val body = relative(offset + 16, count * 8L)
        return List(count) { i ->
            val at = body + i * 8L
            val n = source.u32(at)
            val value = source.u32(at + 4)
            val namedKey = n and 0x80000000L != 0L
            PeLyricEntry(if (namedKey) name(n and 0x7fffffff) else null,
                if (namedKey) null else n, value and 0x7fffffff, value and 0x80000000L != 0L)
        }
    }

    fun find(): ByteArray? {
        for (type in entries(0)) {
            val dedicated = type.name in lyricResourceNames
            if (!type.directory || !dedicated && type.id != 10L) continue // RT_RCDATA
            if (type.at == 0L) continue
            for (item in entries(type.at)) {
                if (!item.directory || (!dedicated && item.name !in lyricResourceNames) ||
                    item.at == 0L || item.at == type.at) continue
                // Neutral resources first, otherwise deterministic language ID order.
                val leaf = entries(item.at).filter { !it.directory && it.id != null }.minByOrNull { it.id!! } ?: continue
                val data = relative(leaf.at, 16)
                val count = source.u32(data + 4)
                if (count !in 1L..BINARY_LYRIC_LIMIT.toLong()) continue
                return source.read(toFileOffset(source.u32(data), count), count)
            }
        }
        return null
    }
}

private class ElfLyricMetadata(bytes: ByteArray) {
    private val source: BinaryLyricView
    private val elf64: Boolean
    private val table: Long
    private val entrySize: Long
    private val entries: Int
    private val strings: ElfSection

    init {
        val init = BinaryLyricView(bytes, ByteOrder.LITTLE_ENDIAN)
        require(init.isMagic(0, "\u007fELF") && init.u8(6) == 1)
        elf64 = when (init.u8(4)) { 1 -> false; 2 -> true; else -> invalidBinaryLyric() }
        source = when (init.u8(5)) {
            1 -> init
            2 -> BinaryLyricView(bytes, ByteOrder.BIG_ENDIAN)
            else -> invalidBinaryLyric()
        }
        val headerSize = if (elf64) 64 else 52
        require(source.bounds(0, headerSize.toLong()) && source.u32(20) == 1L)
        table = word(if (elf64) 40 else 32)
        val pos = if (elf64) 54L else 42L
        entrySize = source.u16(pos + 4).toLong()
        require(table >= headerSize && entrySize == if (elf64) 64L else 40L)
        require(source.bounds(table, entrySize))
        val count = source.u16(pos + 6)
        val names = source.u16(pos + 8)
        val total = if (count == 0) word(table + if (elf64) 32 else 20) else count.toLong()
        require(total in 2..8192 && source.bounds(table, total * entrySize))
        entries = total.toInt()
        val nameIndex = if (names == 65535) source.u32(table + if (elf64) 40 else 24) else names.toLong()
        require(nameIndex in 1 until total)
        strings = section(nameIndex.toInt())
        require(strings.type == 3L && strings.flags and 0x800 == 0L && source.bounds(strings.offset, strings.size))
    }

    private data class ElfSection(val name: Long, val type: Long, val flags: Long, val offset: Long, val size: Long, val alignment: Long)
    private fun word(offset: Long): Long = if (elf64) source.u64(offset) else source.u32(offset)
    private fun section(index: Int): ElfSection {
        val at = table + index * entrySize
        return ElfSection(source.u32(at), source.u32(at + 4), word(at + 8),
            word(at + if (elf64) 24 else 16), word(at + if (elf64) 32 else 20),
            word(at + if (elf64) 48 else 32))
    }

    private fun name(section: ElfSection): String? {
        if (section.name >= strings.size) return null
        val at = strings.offset + section.name
        val size = minOf(64L, strings.size - section.name)
        var length = 0L
        while (length < size && source.u8(at + length) != 0) ++length
        if (length == size) return null
        return String(source.read(at, length), Charsets.US_ASCII)
    }

    fun find(): ByteArray? {
        for (i in 1 until entries) {
            val s = section(i)
            if (s.flags and 0x800 != 0L) continue // SHF_COMPRESSED
            val name = name(s)
            if (s.type == 1L && name in elfLyricSections && s.size in 1..BINARY_LYRIC_LIMIT.toLong()) {
                return source.read(s.offset, s.size) // SHT_PROGBITS
            }
            if (s.type == 7L && name in elfLyricNotes) readNote(s)?.let { return it } // SHT_NOTE
        }
        return null
    }

    private fun readNote(section: ElfSection): ByteArray? {
        require(section.size in 12..BINARY_LYRIC_LIMIT.toLong() && source.bounds(section.offset, section.size))
        val alignment = if (section.alignment == 8L) 8L else 4L
        fun padded(size: Long) = (size + alignment - 1) / alignment * alignment
        var at = section.offset
        val end = at + section.size
        var count = 0
        while (at <= end - 12 && ++count <= 256) {
            val names = source.u32(at)
            val desc = source.u32(at + 4)
            if (names > end - at - 12 || desc > end - at - 12) return null
            val descAt = at + padded(12 + names)
            val next = descAt + padded(desc)
            if (next > end) return null
            if (names in 5L..7L && desc > 0L) {
                val owner = String(source.read(at + 12, names), Charsets.US_ASCII).trimEnd('\u0000').uppercase(Locale.ROOT)
                if (owner == "LYRICS" || owner == "LYRIC") return source.read(descAt, desc)
            }
            at = next
        }
        return null
    }
}

private fun invalidBinaryLyric(): Nothing = throw IllegalArgumentException("Unsupported executable metadata layout")
