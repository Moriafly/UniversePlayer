package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32

internal interface LyricDisk {
    val size: Long
    fun read(offset: Long, count: Int): ByteArray?
}

/** Return false to stop; read() is valid only during the visit. */
internal fun interface LyricImageVisitor {
    fun visit(path: String, size: Long, read: () -> ByteArray?): Boolean
}

private const val MAX_MEMBER_BYTES = 1_048_576
internal val diskLyricExtensions = setOf("iso", "img", "vhd", "vpc", "vhdx", "vmdk", "vdi", "qcow2", "dmg", "wim", "esd")

fun isLyricDiskImage(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in diskLyricExtensions

/** Scan a seekable selected file, without attaching it to the OS or following host references. */
fun decodeDiskImageLyrics(
    channel: FileChannel,
    name: String,
    preferredName: String? = null,
    checkActive: () -> Unit = {},
): String? {
    val disk = ChannelLyricDisk(channel, checkActive)
    return decodeDiskImageLyrics(disk, name, preferredName)
}

fun decodeDiskImageLyrics(file: File, name: String, preferredName: String? = null): String? =
    RandomAccessFile(file, "r").use { decodeDiskImageLyrics(it.channel, name, preferredName) }

internal fun decodeDiskImageLyrics(input: LyricDisk, name: String, preferredName: String? = null): String? {
    val extension = name.substringAfterLast('.', "").lowercase()
    val disk = when (extension) {
        "iso", "img" -> input
        "vpc" -> openVhdLyricDisk(input, "vhd") // QEMU names the classic VHD driver vpc.
        "vhd", "vhdx" -> openVhdLyricDisk(input, extension)
        "vmdk", "vdi" -> openVmdkVdiLyricDisk(input, extension)
        "qcow2", "dmg" -> openQcowDmgLyricDisk(input, extension)
        else -> null
    } ?: return null
    val choice = DiskLyricChoice(preferredName ?: name.substringBeforeLast('.'))
    val volumes = sequenceOf(disk) + diskPartitions(disk).asSequence()
    for (volume in volumes) {
        if (!scanIsoLyricDisk(volume, choice) && !scanFatLyricDisk(volume, choice) && !scanNtfsLyricDisk(volume, choice)) {
            scanHfsLyricDisk(volume, choice)
        }
        if (choice.done) break
    }
    return choice.result
}

/** Share ordering between filesystems. Avoid importing arbitrary README files as song lyrics. */
internal class DiskLyricChoice(preferredName: String?) : LyricImageVisitor {
    private val preferred = preferredName?.trim()?.lowercase().orEmpty()
    private var remaining = 64
    private var best = -1
    var result: String? = null
        private set
    val done: Boolean get() = best >= 120 || remaining <= 0

    override fun visit(path: String, size: Long, read: () -> ByteArray?): Boolean {
        if (done) return false
        if (size !in 1..MAX_MEMBER_BYTES.toLong()) return true
        val file = path.substringAfterLast('/')
        val stem = file.substringBeforeLast('.').lowercase()
        val extension = file.substringAfterLast('.', "").lowercase()
        val explicit = stem == "lyrics" || stem == "lyric" || stem.endsWith(".lyrics") ||
            path.split('/').dropLast(1).any { it.equals("lyrics", true) || it.equals("歌词", true) }
        val matched = preferred.isNotBlank() && (stem == preferred || stem == "$preferred.lyrics")
        val base = when {
            extension in timedExtensions -> 20
            extension == "txt" && (explicit || matched) -> 0
            else -> return true
        }
        val rank = base + if (matched) 100 else if (explicit) 30 else 0
        if (rank <= best) return true
        remaining--
        val bytes = read() ?: return !done
        val text = decodeLyricFile(bytes, file) ?: return !done
        if (extension != "txt" && (lyricsFormat(text) == LyricsFormat.TEXT || !canSaveLyrics(text))) return !done
        best = rank
        result = text
        return !done
    }

    companion object {
        private val timedExtensions = setOf(
            "lrc", "lrcutf8", "alrc", "elrc", "eslrc", "lrcv2", "lrcx", "spl", "krc", "qrc", "yrc", "trc",
            "ttml", "ttml2", "srt", "ass", "ssa", "vtt", "webvtt", "dfxp", "itt", "lys", "hrc", "ksc", "mrc", "wsy",
            "lddc", "lqe", "lyl", "zrce",
        )
    }
}

private class ChannelLyricDisk(private val channel: FileChannel, private val checkActive: () -> Unit) : LyricDisk {
    override val size: Long = channel.size()
    private var reads = 0

    override fun read(offset: Long, count: Int): ByteArray? {
        checkActive()
        if (!containsRange(size, offset, count.toLong()) || count !in 0..(16 * 1024 * 1024) ||
            ++reads > 250_000) return null
        val bytes = ByteArray(count)
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) <= 0) return null
        }
        return bytes
    }
}

internal fun containsRange(size: Long, offset: Long, count: Long) =
    size >= 0 && offset in 0..size && count >= 0 && count <= size - offset

private class LyricDiskSection(private val disk: LyricDisk, private val offset: Long, override val size: Long) : LyricDisk {
    override fun read(offset: Long, count: Int): ByteArray? =
        if (containsRange(size, offset, count.toLong())) disk.read(this.offset + offset, count) else null
}

private fun diskPartitions(disk: LyricDisk): List<LyricDisk> {
    val header = disk.read(0, 512) ?: return emptyList()
    if (header[0] == 0x45.toByte() && header[1] == 0x52.toByte()) {
        val unit = (header[2].toInt() and 255) * 256 + (header[3].toInt() and 255)
        if (unit in 512..4096 && unit and (unit - 1) == 0) return appleMapPartitions(disk, unit)
    }
    if (header[510] != 0x55.toByte() || header[511] != 0xaa.toByte()) return emptyList()
    val partitions = List(4) { 446 + 16 * it }
    // A protective MBR never authorizes using the entire virtual disk as a partition.
    if (partitions.any { header[it + 4] == 0xee.toByte() }) {
        return listOf(512, 4096).firstNotNullOfOrNull { gptPartitions(disk, it) }.orEmpty()
    }
    return partitions.mapNotNull { at ->
        val kind = header[at + 4].toInt() and 255
        if (kind in setOf(0, 5, 15, 0x85)) return@mapNotNull null
        val first = header.diskU32(at + 8)
        val count = header.diskU32(at + 12)
        disk.section(first, count, 512)
    }
}

private fun appleMapPartitions(disk: LyricDisk, unit: Int): List<LyricDisk> {
    val first = disk.read(unit.toLong(), 512) ?: return emptyList()
    val count = first.apmU32(4).takeIf { it in 1..256 && it < disk.size / unit } ?: return emptyList()
    return (1L..count).mapNotNull { index ->
        val record = if (index == 1L) first else disk.read(index * unit, 512) ?: return@mapNotNull null
        if (record[0] != 0x50.toByte() || record[1] != 0x4d.toByte()) return@mapNotNull null
        val kind = record.copyOfRange(48, 80).decodeToString().substringBefore('\u0000')
        if (kind !in setOf("Apple_HFS", "DOS_FAT_32", "DOS_FAT_16")) return@mapNotNull null
        disk.section(record.apmU32(8), record.apmU32(12), unit)
    }
}

private fun ByteArray.apmU32(at: Int): Long = (0..3).fold(0L) { value, i ->
    (value shl 8) or (this[at + i].toLong() and 255)
}

private fun gptPartitions(disk: LyricDisk, sectorSize: Int): List<LyricDisk>? {
    val header = disk.read(sectorSize.toLong(), sectorSize) ?: return null
    if (header.copyOfRange(0, 8).decodeToString() != "EFI PART") return null
    val headerSize = header.diskU32(12).takeIf { it in 92L..sectorSize.toLong() }?.toInt() ?: return null
    val headerCrc = header.diskU32(16)
    val check = header.copyOf(headerSize).apply { fill(0, 16, 20) }
    if (crc(check) != headerCrc || header.diskI64(24) != 1L) return null
    val tableLba = header.diskI64(72)
    val entryCount = header.diskU32(80)
    val entrySize = header.diskU32(84)
    if (tableLba !in 2..disk.size / sectorSize || entryCount !in 1..4096 ||
        entrySize !in 128..1024 || entrySize % 8 != 0L || entryCount * entrySize > 1_048_576L) return null
    val table = disk.read(tableLba * sectorSize, (entrySize * entryCount).toInt()) ?: return null
    if (crc(table) != header.diskU32(88)) return null
    return List(entryCount.toInt()) { it * entrySize.toInt() }.mapNotNull { at ->
        if ((at until at + 16).all { table[it] == 0.toByte() }) return@mapNotNull null
        val first = table.diskI64(at + 32)
        val last = table.diskI64(at + 40)
        val firstUsable = header.diskI64(40)
        val lastUsable = header.diskI64(48)
        if (first < firstUsable || last > lastUsable || first <= 0 || last < first ||
            last >= disk.size / sectorSize) return@mapNotNull null
        disk.section(first, last - first + 1, sectorSize)
    }.take(128)
}

private fun LyricDisk.section(first: Long, count: Long, unit: Int): LyricDisk? {
    if (first !in 1..size / unit || count !in 1..(size / unit - first)) return null
    return LyricDiskSection(this, first * unit, count * unit)
}

private fun crc(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value
private fun ByteArray.diskU32(at: Int): Long = (0..3).fold(0L) { value, byte ->
    value or ((this[at + byte].toLong() and 255) shl (byte * 8))
}
private fun ByteArray.diskI64(at: Int): Long = diskU32(at) or (diskU32(at + 4) shl 32)
