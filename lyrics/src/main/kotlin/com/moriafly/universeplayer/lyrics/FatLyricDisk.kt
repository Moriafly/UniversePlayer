package com.moriafly.universeplayer.lyrics

import java.util.Locale

/** Enumerates FAT12/16/32 files. The disk must already point at the filesystem's first sector. */
internal fun scanFatLyricDisk(disk: LyricDisk, visitor: LyricImageVisitor): Boolean {
    val volume = FatLyricVolume.open(disk) ?: return false
    volume.scan(visitor)
    return true
}

private const val FAT_DIR_LIMIT = 1_048_576
private const val FAT_FILE_LIMIT = 1_048_576
private const val FAT_DEPTH_LIMIT = 16
private const val FAT_PATH_LIMIT = 1024
private const val FAT_ENTRY_BYTES = 32
private const val FAT_LFN_UNITS = 13
private const val FAT_LFN_PARTS = 20
private val FAT_LFN_OFFSETS = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)

private data class FatLyricGeometry(
    val kind: Int,
    val volumeBytes: Long,
    val sectorBytes: Int,
    val clusterBytes: Int,
    val clusterCount: Long,
    val fatOffset: Long,
    val fatBytes: Long,
    val rootOffset: Long,
    val rootBytes: Long,
    val rootCluster: Long,
    val dataOffset: Long,
) {
    val lastCluster: Long get() = clusterCount + 1
}

private class FatLyricVolume(
    private val disk: LyricDisk,
    private val geometry: FatLyricGeometry,
) {
    private val fatSectors = LinkedHashMap<Long, ByteArray>()
    private val visitedDirectories = mutableSetOf<Long>()
    private var directoryBudget = FAT_DIR_LIMIT
    private var stopped = false

    fun scan(visitor: LyricImageVisitor) {
        if (geometry.kind == 32) scanDirectory(geometry.rootCluster, "", 0, visitor)
        else {
            val names = FatLongNames()
            var offset = geometry.rootOffset
            var left = geometry.rootBytes
            while (left > 0 && !stopped) {
                val count = minOf(left, geometry.sectorBytes.toLong()).toInt()
                val bytes = readDirectory(offset, count) ?: break
                if (!scanEntries(bytes, "", 0, visitor, names)) break
                offset += count
                left -= count
            }
        }
    }

    private fun scanDirectory(
        first: Long,
        parent: String,
        depth: Int,
        visitor: LyricImageVisitor,
    ) {
        if (stopped || depth > FAT_DEPTH_LIMIT || !validCluster(first) ||
            !visitedDirectories.add(first)
        ) return
        val names = FatLongNames()
        var cluster = first
        val chain = mutableSetOf<Long>()
        while (!stopped && validCluster(cluster) && chain.add(cluster)) {
            val bytes = readDirectory(clusterAddress(cluster), geometry.clusterBytes) ?: break
            if (!scanEntries(bytes, parent, depth, visitor, names)) break
            cluster = nextCluster(cluster) ?: break
        }
    }

    private fun scanEntries(
        bytes: ByteArray,
        parent: String,
        depth: Int,
        visitor: LyricImageVisitor,
        names: FatLongNames,
    ): Boolean {
        var p = 0
        while (!stopped && p + FAT_ENTRY_BYTES <= bytes.size) {
            val first = bytes.fatU8(p)
            if (first == 0) return false
            if (first == 0xe5) {
                names.clear()
            } else {
                val attribute = bytes.fatU8(p + 11)
                when {
                    attribute == 0x0f -> names.take(bytes, p)
                    attribute and 0xc8 != 0 -> names.clear()
                    else -> {
                        val name = names.finish(bytes, p) ?: fatShortName(bytes, p)
                        if (validFatName(name)) {
                            val path = if (parent.isEmpty()) name else "$parent/$name"
                            if (path.length <= FAT_PATH_LIMIT) {
                                val low = bytes.fatU16(p + 26).toLong()
                                val high = if (geometry.kind == 32) bytes.fatU16(p + 20).toLong() and 0x0fff else 0
                                val cluster = low or (high shl 16)
                                if (attribute and 0x10 != 0) {
                                    scanDirectory(cluster, path, depth + 1, visitor)
                                } else {
                                    val size = bytes.fatU32(p + 28)
                                    if (size == 0L || validCluster(cluster)) {
                                        if (!visitor.visit(path, size) { loadFile(cluster, size) }) stopped = true
                                    }
                                }
                            }
                        }
                    }
                }
            }
            p += FAT_ENTRY_BYTES
        }
        return !stopped
    }

    private fun readDirectory(offset: Long, count: Int): ByteArray? {
        if (count > directoryBudget) {
            stopped = true
            return null
        }
        directoryBudget -= count
        return read(offset, count)
    }

    private fun loadFile(first: Long, size: Long): ByteArray? {
        if (size !in 0..FAT_FILE_LIMIT.toLong()) return null
        val output = ByteArray(size.toInt())
        if (output.isEmpty()) return output
        var offset = 0
        var cluster = first
        val visited = mutableSetOf<Long>()
        while (offset < output.size) {
            if (!validCluster(cluster) || !visited.add(cluster)) return null
            val count = minOf(output.size - offset, geometry.clusterBytes)
            val chunk = read(clusterAddress(cluster), count) ?: return null
            chunk.copyInto(output, offset)
            offset += count
            if (offset < output.size) cluster = nextCluster(cluster) ?: return null
        }
        return output
    }

    private fun read(offset: Long, count: Int): ByteArray? {
        if (offset < 0 || count < 0 || offset > geometry.volumeBytes ||
            count.toLong() > geometry.volumeBytes - offset
        ) return null
        return disk.read(offset, count)?.takeIf { it.size == count }
    }

    private fun clusterAddress(cluster: Long) =
        geometry.dataOffset + (cluster - 2) * geometry.clusterBytes

    private fun validCluster(cluster: Long): Boolean =
        cluster in 2L..geometry.lastCluster && cluster < reservedCluster

    private val reservedCluster: Long
        get() = when (geometry.kind) { 12 -> 0x0ff0L; 16 -> 0xfff0L; else -> 0x0fff_fff0L }

    private fun fatByte(address: Long): Int? {
        if (address !in 0 until geometry.fatBytes) return null
        val sector = address / geometry.sectorBytes
        val content = fatSectors.remove(sector)
            ?: read(geometry.fatOffset + sector * geometry.sectorBytes, geometry.sectorBytes)
            ?: return null
        fatSectors[sector] = content
        if (fatSectors.size > 8) fatSectors.remove(fatSectors.keys.first())
        return content.fatU8((address % geometry.sectorBytes).toInt())
    }

    private fun fatEntry(cluster: Long): Long? {
        val offset = when (geometry.kind) {
            12 -> cluster + cluster / 2
            16 -> cluster * 2
            else -> cluster * 4
        }
        val a = fatByte(offset)?.toLong() ?: return null
        val b = fatByte(offset + 1)?.toLong() ?: return null
        val low = a or (b shl 8)
        return when (geometry.kind) {
            12 -> if ((cluster and 1) == 0L) low and 0x0fff else low ushr 4
            16 -> low
            else -> {
                val c = fatByte(offset + 2)?.toLong() ?: return null
                val d = fatByte(offset + 3)?.toLong() ?: return null
                (low or (c shl 16) or (d shl 24)) and 0x0fff_ffff
            }
        }
    }

    private fun nextCluster(cluster: Long): Long? {
        val next = fatEntry(cluster) ?: return null
        return next.takeIf(::validCluster)
    }

    companion object {
        fun open(disk: LyricDisk): FatLyricVolume? {
            if (disk.size < 512) return null
            val boot = disk.read(0, 512)?.takeIf { it.size == 512 } ?: return null
            if (boot.fatU8(510) != 0x55 || boot.fatU8(511) != 0xaa) return null
            if (boot.fatU8(0) != 0xe9 && (boot.fatU8(0) != 0xeb || boot.fatU8(2) != 0x90)) return null
            val sector = boot.fatU16(11)
            val perCluster = boot.fatU8(13)
            val reserved = boot.fatU16(14)
            val fats = boot.fatU8(16)
            val rootEntries = boot.fatU16(17)
            val media = boot.fatU8(21)
            val fat16Size = boot.fatU16(22)
            val totalSectors = boot.fatU16(19).toLong().takeIf { it > 0 } ?: boot.fatU32(32)
            val fatSize = fat16Size.toLong().takeIf { it > 0 } ?: boot.fatU32(36)
            if (sector !in setOf(512, 1024, 2048, 4096) ||
                perCluster !in 1..128 || (perCluster and (perCluster - 1)) != 0 ||
                sector * perCluster > 65_536 || reserved == 0 || fats !in 1..4 ||
                fatSize == 0L || totalSectors == 0L || media !in setOf(0xf0, 0xf8, 0xf9, 0xfa, 0xfb, 0xfc, 0xfd, 0xfe, 0xff)
            ) return null
            val volume = totalSectors * sector
            if (volume > disk.size) return null
            val rootBytes = rootEntries.toLong() * FAT_ENTRY_BYTES
            val rootSectors = (rootBytes + sector - 1) / sector
            val rootSector = reserved + fats * fatSize
            val firstData = rootSector + rootSectors
            if (firstData >= totalSectors) return null
            val clusters = (totalSectors - firstData) / perCluster
            if (clusters !in 1L..0x0fff_ffeeL) return null
            val kind = if (clusters < 4085) 12 else if (clusters < 65525) 16 else 32
            if (kind == 32 && (fat16Size != 0 || rootEntries != 0 || boot.fatU16(42) != 0)) return null
            if (kind != 32 && (fat16Size == 0 || rootEntries == 0)) return null
            val rootCluster = if (kind == 32) boot.fatU32(44) and 0x0fff_ffff else 0
            if (kind == 32 && rootCluster !in 2..(clusters + 1)) return null
            val flags = if (kind == 32) boot.fatU16(40) else 0
            val active = if (flags and 0x80 != 0) flags and 0x0f else 0
            if (active >= fats) return null
            val fatBytes = fatSize * sector
            val entries = clusters + 2
            if ((entries * kind + 7) / 8 > fatBytes) return null
            val fatOffset = (reserved + fatSize * active) * sector
            val geometry = FatLyricGeometry(
                kind, volume, sector, sector * perCluster, clusters, fatOffset, fatBytes,
                rootSector * sector, rootBytes, rootCluster, firstData * sector,
            )
            val result = FatLyricVolume(disk, geometry)
            val entry0 = result.fatEntry(0) ?: return null
            if ((entry0 and 0xff) != media.toLong()) return null
            return result
        }
    }
}

private class FatLongNames {
    private val chars = CharArray(FAT_LFN_UNITS * FAT_LFN_PARTS)
    private var expected = -1
    private var length = 0
    private var checksum = -1

    fun clear() { expected = -1; length = 0; checksum = -1 }

    fun take(bytes: ByteArray, offset: Int) {
        val ord = bytes.fatU8(offset)
        val seq = ord and 0x1f
        if (seq !in 1..FAT_LFN_PARTS || ord and 0xa0 != 0 ||
            bytes.fatU8(offset + 12) != 0 || bytes.fatU16(offset + 26) != 0
        ) {
            clear()
            return
        }
        val sum = bytes.fatU8(offset + 13)
        if (ord and 0x40 != 0) {
            expected = seq
            length = seq * FAT_LFN_UNITS
            checksum = sum
        }
        if (seq != expected || checksum != sum) {
            clear()
            return
        }
        for ((index, byteIndex) in FAT_LFN_OFFSETS.withIndex()) {
            chars[(seq - 1) * FAT_LFN_UNITS + index] = bytes.fatU16(offset + byteIndex).toChar()
        }
        expected--
    }

    fun finish(bytes: ByteArray, offset: Int): String? {
        var out: String? = null
        if (expected == 0 && fatShortChecksum(bytes, offset) == checksum) {
            val terminator = (0 until length).firstOrNull { chars[it] == '\u0000' } ?: length
            if (terminator in 1..255 &&
                (terminator + 1 until length).all { chars[it] == '\uffff' || chars[it] == '\u0000' }
            ) {
                val name = chars.concatToString(0, terminator)
                if (validFatName(name)) out = name
            }
        }
        clear()
        return out
    }
}

private fun fatShortChecksum(bytes: ByteArray, offset: Int): Int {
    var sum = 0
    repeat(11) { index ->
        sum = (((sum ushr 1) or ((sum and 1) shl 7)) + bytes.fatU8(offset + index)) and 255
    }
    return sum
}

private val fatCp437High =
    "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»" +
    "░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌" +
    "█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ "

private fun fatShortName(bytes: ByteArray, offset: Int): String {
    fun part(start: Int, end: Int, lower: Boolean): String {
        val value = buildString {
            for (index in start until end) {
                val byte = bytes.fatU8(offset + index).let { if (index == 0 && it == 5) 0xe5 else it }
                append(if (byte < 128) byte.toChar() else fatCp437High[byte - 128])
            }
        }.trimEnd(' ')
        return if (lower) value.lowercase(Locale.ROOT) else value
    }
    val cases = bytes.fatU8(offset + 12)
    val name = part(0, 8, cases and 8 != 0)
    val extension = part(8, 11, cases and 16 != 0)
    return if (name.isNotEmpty() && extension.isNotEmpty()) "$name.$extension" else name
}

internal fun validFatName(name: String): Boolean {
    if (name.isBlank() || name == "." || name == ".." || name.endsWith('.') || name.endsWith(' ')) return false
    var i = 0
    while (i < name.length) {
        val char = name[i++]
        if (char.code < 32 || char.code == 127 || char == '\uffff' || char == '\ufffe' ||
            char in "/\\:\"*?<>|"
        ) return false
        if (char.isHighSurrogate()) {
            if (i == name.length || !name[i++].isLowSurrogate()) return false
        } else if (char.isLowSurrogate()) return false
    }
    return true
}

private fun ByteArray.fatU8(p: Int) = this[p].toInt() and 255
private fun ByteArray.fatU16(p: Int) = fatU8(p) or (fatU8(p + 1) shl 8)
private fun ByteArray.fatU32(p: Int) = fatU16(p).toLong() or (fatU16(p + 2).toLong() shl 16)
