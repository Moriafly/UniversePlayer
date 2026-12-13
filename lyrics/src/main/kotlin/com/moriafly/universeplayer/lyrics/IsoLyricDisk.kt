package com.moriafly.universeplayer.lyrics

private const val ISO_SECTOR = 2048
private const val ISO_PAYLOAD_LIMIT = 1024 * 1024
private const val ISO_METADATA_LIMIT = 8 * 1024 * 1024
private const val ISO_ENTRY_LIMIT = 16_384

private data class IsoExtent(
    val sector: Long,
    val bytes: Long,
    val flags: Int,
    val name: String? = null
) {
    val directory get() = flags and 2 != 0
    val continued get() = flags and 128 != 0
    val position get() = sector * ISO_SECTOR
}

private data class IsoVolume(val bytes: Long, val root: IsoExtent, val joliet: Boolean)
private data class IsoDirectory(val prefix: String, val extent: IsoExtent, val depth: Int)

/** Recognize a byte-for-byte ECMA-119 disk image and enumerate local file extents read-only. */
internal fun scanIsoLyricDisk(disk: LyricDisk, visitor: LyricImageVisitor): Boolean {
    var primary: IsoVolume? = null
    var joliet: IsoVolume? = null
    var ended = false
    for (sector in 16 until 80) {
        val descriptor = disk.isoRead(sector.toLong() * ISO_SECTOR, ISO_SECTOR) ?: return false
        if (!descriptor.hasIsoIdentifier()) return false
        when (descriptor.isoU8(0)) {
            1 -> if (primary == null) primary = readIsoVolume(descriptor, disk.size, joliet = false)
            2 -> if (joliet == null && descriptor.isJolietDescriptor()) {
                joliet = readIsoVolume(descriptor, disk.size, joliet = true)
            }
            255 -> {
                ended = true
                break
            }
        }
    }
    // A primary volume descriptor is mandatory even when using its Joliet supplement.
    val pvd = primary ?: return false
    if (!ended) return false
    val volume = joliet ?: pvd

    val queue = ArrayDeque<IsoDirectory>()
    val seenDirectories = mutableSetOf<Long>()
    queue += IsoDirectory("", volume.root, 0)
    seenDirectories += volume.root.sector
    var metadata = 0L
    var entries = 0
    while (queue.isNotEmpty()) {
        val (prefix, directory, depth) = queue.removeFirst()
        if (directory.bytes > ISO_METADATA_LIMIT - metadata) continue
        var position = directory.position
        var remaining = directory.bytes
        var skipContinuation: String? = null
        while (remaining > 0) {
            val count = minOf(remaining, ISO_SECTOR.toLong()).toInt()
            if (metadata + count > ISO_METADATA_LIMIT) return true
            metadata += count
            val data = disk.isoRead(position, count) ?: break
            var offset = 0
            while (offset < count) {
                val size = data.isoU8(offset)
                if (size == 0) break // Unused portion of this logical sector.
                if (size < 34 || size > count - offset) break
                if (++entries > ISO_ENTRY_LIMIT) return true
                val record = parseIsoRecord(data, offset, size, volume.bytes, volume.joliet)
                offset += size
                val recordName = record?.name ?: continue
                if (skipContinuation != null && recordName == skipContinuation) {
                    if (!record.continued) skipContinuation = null
                    continue
                }
                skipContinuation = null
                if (record.continued) {
                    skipContinuation = recordName
                    continue
                }
                if (record.flags and 4 != 0) continue // Associated file (for example a resource fork).
                val path = prefix + recordName
                if (path.length > 1024) continue
                if (record.directory) {
                    if (depth < 16 && record.bytes > 0 && seenDirectories.size < 2048 &&
                        seenDirectories.add(record.sector)) {
                        queue += IsoDirectory("$path/", record, depth + 1)
                    }
                } else {
                    val keepGoing = visitor.visit(path, record.bytes) {
                        if (record.bytes in 1..ISO_PAYLOAD_LIMIT.toLong()) {
                            disk.isoRead(record.position, record.bytes.toInt())
                        } else null
                    }
                    if (!keepGoing) return true
                }
            }
            remaining -= count
            position += count
        }
    }
    return true
}

private fun readIsoVolume(data: ByteArray, imageSize: Long, joliet: Boolean): IsoVolume? {
    if (data.isoBoth16(128) != ISO_SECTOR) return null
    val blocks = data.isoBoth32(80) ?: return null
    val bytes = blocks * ISO_SECTOR
    if (bytes !in (18L * ISO_SECTOR)..imageSize) return null
    val rootSize = data.isoU8(156)
    if (data.isoU8(188) != 1 || data.isoU8(189) != 0) return null
    val root = parseIsoRecord(data, 156, rootSize, bytes, joliet) ?: return null
    if (!root.directory || root.continued || root.bytes == 0L || root.name != null) return null
    return IsoVolume(bytes, root, joliet)
}

private fun parseIsoRecord(
    data: ByteArray,
    at: Int,
    length: Int,
    volumeBytes: Long,
    joliet: Boolean
): IsoExtent? {
    if (length !in 34..(data.size - at)) return null
    val nameLength = data.isoU8(at + 32)
    if (nameLength == 0 || nameLength > length - 33) return null
    val extent = data.isoBoth32(at + 2) ?: return null
    val bytes = data.isoBoth32(at + 10) ?: return null
    val flags = data.isoU8(at + 25)
    if (data.isoU8(at + 26) != 0 || data.isoU8(at + 27) != 0) return null // Interleaving.
    if (data.isoBoth16(at + 28) != 1) return null // Not a multi-volume filesystem.
    val sector = extent + data.isoU8(at + 1) // Skip extended-attribute record blocks.
    val position = sector * ISO_SECTOR
    if (position > volumeBytes || bytes > volumeBytes - position) return null
    val nameAt = at + 33
    if (nameLength == 1 && data.isoU8(nameAt) in 0..1) return IsoExtent(sector, bytes, flags)
    val rawName = try {
        if (joliet) {
            if (nameLength % 2 != 0) return null
            Charsets.UTF_16BE.newDecoder().decode(java.nio.ByteBuffer.wrap(data, nameAt, nameLength)).toString()
        } else {
            // ISO 9660 primary identifiers use the ASCII character set.
            if ((nameAt until nameAt + nameLength).any { data.isoU8(it) !in 32..126 }) return null
            data.decodeToString(nameAt, nameAt + nameLength)
        }
    } catch (_: java.nio.charset.CharacterCodingException) {
        return null
    }
    val name = normalizeIsoName(rawName, flags and 2 != 0) ?: return null
    return IsoExtent(sector, bytes, flags, name)
}

private fun normalizeIsoName(raw: String, directory: Boolean): String? {
    val name = if (directory) raw else {
        // File version is optional in Joliet archives.
        val marker = raw.lastIndexOf(';')
        if (marker >= 0 && marker < raw.lastIndex && raw.substring(marker + 1).all { it in '0'..'9' }) {
            raw.substring(0, marker).removeSuffix(".")
        } else raw
    }
    return name.takeIf {
        it.isNotBlank() && it != "." && it != ".." &&
            it.none { ch -> ch == '/' || ch == '\\' || ch == ':' || ch.isISOControl() }
    }
}

private fun LyricDisk.isoRead(offset: Long, count: Int): ByteArray? {
    if (offset < 0 || count < 0 || offset > size - count) return null
    return read(offset, count)?.takeIf { it.size == count }
}

private fun ByteArray.hasIsoIdentifier(): Boolean =
    isoU8(1) == 'C'.code && isoU8(2) == 'D'.code && isoU8(3) == '0'.code &&
        isoU8(4) == '0'.code && isoU8(5) == '1'.code && isoU8(6) == 1

private fun ByteArray.isJolietDescriptor(): Boolean =
    isoU8(88) == '%'.code && isoU8(89) == '/'.code && isoU8(90) in listOf('@'.code, 'C'.code, 'E'.code)

private fun ByteArray.isoU8(pos: Int) = this[pos].toInt() and 255

private fun ByteArray.isoBoth16(pos: Int): Int? {
    val little = isoU8(pos) or (isoU8(pos + 1) shl 8)
    val big = (isoU8(pos + 2) shl 8) or isoU8(pos + 3)
    return little.takeIf { it == big }
}

private fun ByteArray.isoBoth32(pos: Int): Long? {
    var little = 0L
    var big = 0L
    repeat(4) { i ->
        little = little or (isoU8(pos + i).toLong() shl (i * 8))
        big = (big shl 8) or isoU8(pos + 4 + i).toLong()
    }
    return little.takeIf { it == big }
}
