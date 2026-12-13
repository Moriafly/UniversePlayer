package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private const val LocalArchiveScanLimit = 32 * 1024 * 1024
private const val LocalArchiveMaxMembers = 4096
private val StoredRar4 = byteArrayOf(82, 97, 114, 33, 26, 7, 0)
private val StoredRar5 = byteArrayOf(82, 97, 114, 33, 26, 7, 1, 0)

internal typealias PackedLyricMember = (String, Long, () -> ByteArray?) -> Unit

/** Microsoft Cabinet: single cabinet, NONE and MSZIP folders, never spanning cabinets. */
internal fun scanCabinetLyricMembers(
    file: File,
    check: () -> Unit,
    isCandidate: (String, Long) -> Boolean,
    offer: PackedLyricMember,
): Boolean = RandomAccessFile(file, "r").use { input ->
    val end = input.length()
    if (end < 36 || input.readInt() != 0x4D534346) return@use false
    input.seek(8)
    if (input.leLong() != end) return@use false
    input.seek(16)
    val filesAt = input.leLong()
    input.skipBytes(4)
    val minor = input.readUnsignedByte()
    val major = input.readUnsignedByte()
    val folderCount = input.leShort()
    val fileCount = input.leShort()
    val flags = input.leShort()
    input.skipBytes(4)
    if (major != 1 || minor != 3 || flags and 0xFFFB != 0 || folderCount !in 1..128 ||
        fileCount !in 1..LocalArchiveMaxMembers || filesAt !in input.filePointer until end) return@use false
    val reserved = flags and 4 != 0
    val cabinetReserve = if (reserved) input.leShort() else 0
    val folderReserve = if (reserved) input.readUnsignedByte() else 0
    val dataReserve = if (reserved) input.readUnsignedByte() else 0
    if (input.filePointer + cabinetReserve + folderCount * (8L + folderReserve) > filesAt) return@use false
    input.skipBytes(cabinetReserve)
    val folders = List(folderCount) {
        val blockAt = input.leLong()
        val blockCount = input.leShort()
        val method = input.leShort()
        input.skipBytes(folderReserve)
        if (blockAt !in filesAt until end || blockCount !in 1..2048) return@use false
        CabinetFolder(blockAt, blockCount, method)
    }
    input.seek(filesAt)
    val files = ArrayList<CabinetMember>()
    repeat(fileCount) {
        check()
        if (input.filePointer > end - 16) return@use false
        val size = input.leLong()
        val offset = input.leLong()
        val folder = input.leShort()
        input.skipBytes(4)
        val attributes = input.leShort()
        val raw = input.nullTerminatedName() ?: return@use false
        val path = if (attributes and 0x80 != 0) {
            archiveUtf8(raw) ?: return@use false
        } else raw.toString(Charsets.ISO_8859_1)
        if (folder !in folders.indices) return@use false // no multi-part cabinet links
        if (attributes and 0x10 == 0) files += CabinetMember(path.replace('\\', '/'), folder, offset, size)
    }
    val dataStart = input.filePointer
    if (folders.any { it.at < dataStart }) return@use false
    var remaining = LocalArchiveScanLimit
    for ((index, selected) in files.filter { isCandidate(it.path, it.size) }.groupBy { it.folder }) {
        check()
        val folder = folders[index]
        if (folder.method !in 0..1) continue // Quantum and LZX intentionally unsupported.
        val needed = selected.maxOf { it.offset + it.size }
        if (needed !in 1..remaining.toLong()) return@use false
        val firstFollowing = folders.asSequence().map { it.at }.filter { it > folder.at }.minOrNull() ?: end
        input.seek(folder.at)
        val data = ByteArrayOutputStream(minOf(needed.toInt(), 32_768))
        var dictionary = ByteArray(0)
        for (block in 0 until folder.blocks) {
            check()
            if (data.size() >= needed) break
            if (input.filePointer + 8 + dataReserve > firstFollowing) return@use false
            val checksum = input.leLong()
            val compressed = input.leShort()
            val expanded = input.leShort()
            if (compressed !in 1..38_912 || expanded !in 1..32_768 || input.filePointer + dataReserve + compressed > firstFollowing) return@use false
            val reserve = ByteArray(dataReserve).also(input::readFully)
            val packed = ByteArray(compressed).also(input::readFully)
            val lengths = byteArrayOf(compressed.toByte(), (compressed ushr 8).toByte(), expanded.toByte(), (expanded ushr 8).toByte())
            if (checksum != 0L && checksum.toInt() != (cabinetChecksum(lengths + reserve) xor cabinetChecksum(packed))) return@use false
            val blockData = if (folder.method == 0) packed.takeIf { it.size == expanded }
                else unzipCabinetBlock(packed, expanded, dictionary)
            if (blockData == null || blockData.size > remaining) return@use false
            remaining -= blockData.size
            data.write(blockData)
            val joined = dictionary + blockData
            dictionary = joined.copyOfRange(maxOf(0, joined.size - 32_768), joined.size)
        }
        if (data.size() < needed) return@use false
        val bytes = data.toByteArray()
        for (entry in selected) offer(entry.path, entry.size) {
            bytes.copyOfRange(entry.offset.toInt(), (entry.offset + entry.size).toInt())
        }
    }
    true
}

private data class CabinetFolder(val at: Long, val blocks: Int, val method: Int)
private data class CabinetMember(val path: String, val folder: Int, val offset: Long, val size: Long)

private fun cabinetChecksum(bytes: ByteArray): Int {
    var checksum = 0; var i = 0
    while (i + 4 <= bytes.size) {
        checksum = checksum xor bytes.little32(i).toInt()
        i += 4
    }
    var tail = 0
    while (i < bytes.size) tail = (tail shl 8) or (bytes[i++].toInt() and 255)
    return checksum xor tail
}

private fun unzipCabinetBlock(packed: ByteArray, size: Int, dictionary: ByteArray): ByteArray? {
    if (packed.size < 2 || packed[0] != 67.toByte() || packed[1] != 75.toByte()) return null
    val inflate = Inflater(true)
    try {
        if (dictionary.isNotEmpty()) inflate.setDictionary(dictionary)
        inflate.setInput(packed, 2, packed.size - 2)
        val result = ByteArray(size + 1)
        var written = 0
        while (written < result.size && !inflate.finished()) {
            val count = inflate.inflate(result, written, result.size - written)
            if (count <= 0 && !inflate.finished()) return null
            written += count
        }
        return result.copyOf(size).takeIf { written == size && inflate.finished() && inflate.remaining == 0 }
    } catch (_: DataFormatException) {
        return null
    } finally {
        inflate.end()
    }
}

/** RAR4/RAR5 stored files only. No decompression, password, links, or multi-volume traversal. */
internal fun scanStoredRarLyricMembers(file: File, check: () -> Unit, offer: PackedLyricMember): Boolean =
    RandomAccessFile(file, "r").use { input ->
        if (input.length() < 14) return@use false
        val magic = ByteArray(8).also(input::readFully)
        when {
            magic.contentEquals(StoredRar5) -> scanRar5Members(input, check, offer)
            magic.copyOf(7).contentEquals(StoredRar4) -> {
                input.seek(7)
                scanRar4Members(input, check, offer)
            }
            else -> false
        }
    }

// File framing follows libarchive's archive_read_support_format_rar.c.
private fun scanRar4Members(input: RandomAccessFile, check: () -> Unit, offer: PackedLyricMember): Boolean {
    val length = input.length()
    var main = false
    repeat(LocalArchiveMaxMembers) {
        check()
        val start = input.filePointer
        if (start == length) return main
        if (start > length - 7) return false
        val crc = input.leShort()
        val kind = input.readUnsignedByte()
        val flags = input.leShort()
        val size = input.leShort()
        if (size !in 7..65_535 || start + size > length) return false
        input.seek(start)
        val chunk = ByteArray(size).also(input::readFully)
        if ((CRC32().apply { update(chunk, 2, size - 2) }.value.toInt() and 65535) != crc) return false
        val dataAt = start + size
        val packed = if (flags and 0x8000 != 0 && size >= 11) chunk.little32(7) else 0L
        when (kind) {
            0x73 -> {
                if (main || flags and 0x81 != 0) return false
                main = true
            }
            0x74 -> {
                if (!main || size < 32) return false
                val unpacked = chunk.little32(11)
                var nameAt = 32
                if (flags and 0x0100 != 0) {
                    if (size < 40 || chunk.little32(32) != 0L || chunk.little32(36) != 0L) return false
                    nameAt = 40
                }
                val nameSize = chunk.little16(26)
                val host = chunk[15].toInt() and 255
                val attributes = chunk.little32(28).toInt()
                val isRegular = if (host == 3) attributes and 0xF000 == 0x8000 else attributes and 0x410 == 0
                if (nameSize !in 1..2048 || nameAt + nameSize > size || dataAt + packed > length) return false
                if (flags and 0x07 == 0 && flags and 0xE0 != 0xE0 && isRegular &&
                    chunk[25].toInt() and 255 == 0x30 && packed == unpacked
                ) {
                    // RAR4's ANSI portion remains the compatibility name when optional Unicode
                    // delta bytes are present. Do not guess a name from encoded delta bytes.
                    val raw = chunk.copyOfRange(nameAt, nameAt + nameSize)
                    val n = raw.indexOf(0)
                    val name = raw.copyOf(if (n >= 0) n else raw.size).toString(Charsets.ISO_8859_1).replace('\\', '/')
                    offer(name, unpacked) { readStoredCrc(input, dataAt, unpacked, chunk.little32(16)) }
                }
            }
            0x7B -> return main && flags and 1 == 0
            else -> if (kind !in 0x75..0x7A) return false
        }
        if (packed > length - dataAt) return false
        input.seek(dataAt + packed)
    }
    return false
}

// RAR5 record fields: https://www.rarlab.com/technote.htm
private fun scanRar5Members(input: RandomAccessFile, check: () -> Unit, offer: PackedLyricMember): Boolean {
    val length = input.length()
    var main = false
    repeat(LocalArchiveMaxMembers) {
        check()
        if (input.filePointer > length - 5) return false
        val crc = input.leLong()
        val sizeStart = input.filePointer
        var size = 0
        var step = 0
        while (true) {
            if (step >= 3) return false
            val value = input.readUnsignedByte()
            size = size or ((value and 127) shl (7 * step++))
            if (value and 128 == 0) break
        }
        if (size !in 2..65_536 || input.filePointer + size > length) return false
        val headerEnd = input.filePointer + size
        input.seek(sizeStart)
        val crcArea = ByteArray(size + step).also(input::readFully)
        if (CRC32().apply { update(crcArea) }.value != crc) return false
        val header = Rar5Header(crcArea, step, size + step)
        val kind = header.integer() ?: return false
        val flags = header.integer() ?: return false
        val extra = if (flags and 1L != 0L) header.integer() ?: return false else 0L
        val packed = if (flags and 2L != 0L) header.integer() ?: return false else 0L
        if (extra > header.remaining || packed > length - headerEnd) return false
        header.end -= extra.toInt()
        when (kind) {
            1L -> {
                if (main || (header.integer() ?: return false) and 1 != 0L) return false
                main = true
            }
            2L -> {
                if (!main) return false
                val ff = header.integer() ?: return false
                val unpacked = header.integer() ?: return false
                val attributes = header.integer() ?: return false
                if (ff and 2 != 0L && header.fixed(4) == null) return false
                val dataCrc = if (ff and 4 != 0L) header.fixed(4)?.little32(0) ?: return false else null
                val codec = header.integer() ?: return false
                val host = header.integer() ?: return false
                val nameSize = header.integer()?.takeIf { it in 1..2048 } ?: return false
                val name = header.fixed(nameSize.toInt())?.let(::archiveUtf8) ?: return false
                val regular = if (host == 1L) attributes and 0xF000 == 0x8000L else host == 0L && attributes and 0x410 == 0L
                var ignored = false
                header.pos = header.end
                header.end = crcArea.size
                while (header.remaining > 0) {
                    val recordSize = header.integer()?.takeIf { it in 1..header.remaining.toLong() } ?: return false
                    val end = header.pos + recordSize.toInt()
                    val kindInExtra = header.integer() ?: return false
                    if (header.pos > end) return false
                    if (kindInExtra == 1L || kindInExtra == 5L) ignored = true
                    header.pos = end
                }
                if (flags and 0x18 == 0L && ff and 9 == 0L && codec and 0x0380 == 0L &&
                    unpacked == packed && regular && !ignored
                ) offer(name, unpacked) { readStoredCrc(input, headerEnd, unpacked, dataCrc) }
            }
            3L -> Unit // service record never imported
            4L -> return false // encrypted archive header
            5L -> return main && ((header.integer() ?: return false) and 1L == 0L)
            else -> if (flags and 4L == 0L) return false
        }
        input.seek(headerEnd + packed)
    }
    return false
}

private class Rar5Header(private val data: ByteArray, var pos: Int, var end: Int) {
    val remaining: Int get() = end - pos
    fun fixed(size: Int): ByteArray? =
        if (size !in 0..remaining) null else data.copyOfRange(pos, pos + size).also { pos += size }
    fun integer(): Long? {
        var value = 0L
        repeat(9) { i ->
            if (pos >= end) return null
            val b = data[pos++].toInt() and 255
            value = value or ((b.toLong() and 127) shl (7 * i))
            if (b and 128 == 0) return value
        }
        return null
    }
}

private fun readStoredCrc(input: RandomAccessFile, offset: Long, size: Long, crc: Long?): ByteArray? {
    if (size !in 1L..(4L * 1024 * 1024)) return null
    input.seek(offset)
    val bytes = ByteArray(size.toInt()).also(input::readFully)
    return bytes.takeIf { crc == null || CRC32().apply { update(bytes) }.value == crc }
}

private fun RandomAccessFile.nullTerminatedName(): ByteArray? {
    val name = ByteArrayOutputStream()
    repeat(2048) {
        val next = readUnsignedByte()
        if (next == 0) return name.toByteArray().takeIf(ByteArray::isNotEmpty)
        name.write(next)
    }
    return null
}

private fun RandomAccessFile.leShort() = java.lang.Short.reverseBytes(readShort()).toInt() and 65535
private fun RandomAccessFile.leLong() = java.lang.Integer.reverseBytes(readInt()).toLong() and 0xFFFF_FFFFL
private fun ByteArray.little16(offset: Int) = (this[offset].toInt() and 255) or ((this[offset + 1].toInt() and 255) shl 8)
private fun ByteArray.little32(offset: Int) = (0..3).fold(0L) { value, i -> value or ((this[offset + i].toLong() and 255) shl (i * 8)) }

private fun archiveUtf8(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}
