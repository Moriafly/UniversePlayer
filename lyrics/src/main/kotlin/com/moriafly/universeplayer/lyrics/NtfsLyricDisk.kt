package com.moriafly.universeplayer.lyrics

/** Read regular files from the NTFS MFT without mounting, log replay or following reparse points. */
internal fun scanNtfsLyricDisk(disk: LyricDisk, visitor: LyricImageVisitor): Boolean {
    val boot = disk.read(0, 512) ?: return false
    if (!boot.copyOfRange(3, 11).contentEquals("NTFS    ".toByteArray()) || boot.ntU(510, 2) != 0xaa55L) return false
    val sector = boot.ntU(11, 2).toInt()
    val sectorsPerCluster = boot[13].toInt().let { if (it < 0 && it >= -16) 1 shl -it else it }
    val totalSectors = boot.ntU(40, 8)
    if (sector !in listOf(512, 1024, 2048, 4096) || sectorsPerCluster !in 1..65536 ||
        sectorsPerCluster and (sectorsPerCluster - 1) != 0 || totalSectors !in 1..disk.size / sector) return false
    val cluster = sector.toLong() * sectorsPerCluster
    val recordCode = boot[64].toInt()
    val record = if (recordCode < 0 && recordCode >= -16) 1L shl -recordCode else cluster * recordCode
    val firstMft = boot.ntU(48, 8)
    if (record !in 512..65536 || record % sector != 0L || firstMft !in 1 until (totalSectors / sectorsPerCluster)) return false
    val fs = NtfsLyrics(disk, cluster, sector, record.toInt(), totalSectors * sector)
    return fs.scan(firstMft * cluster, visitor)
}

private class NtfsLyrics(
    private val disk: LyricDisk, private val cluster: Long, private val sector: Int,
    private val recordSize: Int, private val volumeBytes: Long,
) {
    private data class NtRun(val logical: Long, val offset: Long, val count: Long)
    private data class NtStream(val size: Long, val resident: ByteArray? = null, val runs: List<NtRun> = emptyList())
    private data class NtName(val parent: Long, val sequence: Int, val variant: Int, val text: String)
    private data class NtNode(val seq: Int, val name: NtName?, val directory: Boolean, val stream: NtStream?)

    fun scan(firstMft: Long, visitor: LyricImageVisitor): Boolean {
        val first = disk.read(firstMft, recordSize)?.let(::parseRecord) ?: return false
        val mft = first.stream?.takeIf { it.resident == null && it.size >= 16L * recordSize } ?: return false
        val count = minOf(mft.size / recordSize, (32L * 1024 * 1024) / recordSize, 32768L).toInt()
        val dirs = HashMap<Long, NtNode>()
        val files = ArrayList<NtNode>()
        // Cache a read window to avoid one physical I/O per record.
        val batch = maxOf(1, 65536 / recordSize)
        for (start in 0 until count step batch) {
            val n = minOf(batch, count - start)
            val bytes = fetch(mft, start.toLong() * recordSize, n * recordSize) ?: break
            for (i in 0 until n) {
                val number = (start + i).toLong()
                if (number < 5) continue
                val begin = i * recordSize
                val node = parseRecord(bytes.copyOfRange(begin, begin + recordSize)) ?: continue
                if (node.directory) {
                    dirs[number] = node
                } else if (number >= 16 && (node.stream?.size ?: 0L) in 1L..1_048_576L && node.name?.text?.contains('.') == true) {
                    files += node
                }
            }
        }
        val root = dirs[5] ?: return false
        for (node in files) {
            var name = node.name ?: continue
            val path = ArrayList<String>()
            path += name.text
            while (name.parent != 5L && path.size <= 32) {
                val parent = dirs[name.parent]?.takeIf { it.seq == name.sequence } ?: break
                name = parent.name ?: break
                path += name.text
            }
            if (name.parent != 5L || name.sequence != root.seq) continue
            val file = node.stream ?: continue
            if (!visitor.visit(path.asReversed().joinToString("/"), file.size) { fetch(file, 0, file.size.toInt()) }) break
        }
        return true
    }

    private fun parseRecord(bytes: ByteArray): NtNode? {
        if (!bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(70, 73, 76, 69))) return null
        val fixups = bytes.ntU(4, 2).toInt()
        val fixupCount = bytes.ntU(6, 2).toInt()
        if (fixupCount != recordSize / sector + 1 || fixups !in 8..sector - 2 ||
            fixups + 2 * fixupCount > sector - 2) return null
        val usn = bytes.ntU(fixups, 2)
        for (i in 1 until fixupCount) {
            val end = i * sector - 2
            if (bytes.ntU(end, 2) != usn) return null
            bytes[end] = bytes[fixups + 2 * i]
            bytes[end + 1] = bytes[fixups + 2 * i + 1]
        }
        val flags = bytes.ntU(22, 2).toInt()
        if (flags and 1 == 0 || bytes.ntU(32, 8) != 0L) return null
        val used = bytes.ntU(24, 4).takeIf { it in 48L..recordSize.toLong() }?.toInt() ?: return null
        var at = bytes.ntU(20, 2).toInt()
        if (at !in 48..used - 4) return null
        var name: NtName? = null
        var stream: NtStream? = null
        while (at <= used - 4) {
            val type = bytes.ntU(at, 4)
            if (type == 0xffffffffL) return NtNode(bytes.ntU(16, 2).toInt(), name, flags and 2 != 0, stream)
            if (at > used - 16) return null
            val length = bytes.ntU(at + 4, 4).takeIf { it in 24L..(used - at).toLong() }?.toInt() ?: return null
            val named = bytes[at + 9] != 0.toByte()
            val attrFlags = bytes.ntU(at + 12, 2)
            val resident = bytes[at + 8] == 0.toByte()
            // Extent-list records, encrypted/compressed data and redirecting reparse points are not evaluated.
            if (type == 0xc0L || type == 0x20L) return null
            if (!named && (type == 0x30L || type == 0x80L) && attrFlags == 0L) {
                if (resident) {
                    val size = bytes.ntU(at + 16, 4)
                    val offset = bytes.ntU(at + 20, 2).toInt()
                    if (offset !in 24..length || size > length - offset) return null
                    val value = at + offset
                    if (type == 0x80L) {
                        stream = NtStream(size, bytes.copyOfRange(value, value + size.toInt()))
                    } else if (size >= 66) {
                        val variant = bytes[value + 65].toInt() and 255
                        val chars = bytes[value + 64].toInt() and 255
                        if (variant in listOf(0, 1, 3) && chars > 0 && 66 + 2 * chars <= size &&
                            (name == null || name.variant == 0 && variant != 0)) {
                            val text = bytes.copyOfRange(value + 66, value + 66 + 2 * chars).toString(Charsets.UTF_16LE)
                            if (text != "." && text != ".." && text.none { it == '/' || it == '\\' || it == '\u0000' }) {
                                val ref = bytes.ntU(value, 8)
                                name = NtName(ref and 0xffffffffffffL, (ref ushr 48).toInt(), variant, text)
                            }
                        }
                    }
                } else if (type == 0x80L) {
                    stream = nonResident(bytes, at, length)
                }
            }
            at += length
        }
        return null
    }

    private fun nonResident(bytes: ByteArray, at: Int, length: Int): NtStream? {
        if (length < 64 || bytes.ntU(at + 16, 8) != 0L || bytes.ntU(at + 34, 2) != 0L) return null
        val size = bytes.ntU(at + 48, 8).takeIf { it in 1..volumeBytes } ?: return null
        if (size != bytes.ntU(at + 56, 8)) return null
        val offset = bytes.ntU(at + 32, 2).toInt()
        if (offset !in 64 until length) return null
        var position = at + offset
        var lcn = 0L
        var logical = 0L
        val runs = ArrayList<NtRun>()
        while (position < at + length) {
            val lengths = bytes[position++].toInt() and 255
            if (lengths == 0) return NtStream(size, runs = runs).takeIf { logical >= size }
            val nLength = lengths and 15
            val nOffset = lengths ushr 4
            if (nLength !in 1..8 || nOffset !in 1..8 || position + nLength + nOffset > at + length) return null
            val clusters = bytes.ntU(position, nLength)
            position += nLength
            val shift = 64 - 8 * nOffset
            val delta = (bytes.ntU(position, nOffset) shl shift) shr shift
            position += nOffset
            val totalClusters = volumeBytes / cluster
            if (clusters !in 1..totalClusters || delta !in -lcn..totalClusters - lcn) return null
            lcn += delta
            if (clusters > totalClusters - lcn || clusters * cluster > volumeBytes - logical) return null
            runs += NtRun(logical, lcn * cluster, clusters * cluster)
            logical += clusters * cluster
        }
        return null
    }

    private fun fetch(stream: NtStream, offset: Long, count: Int): ByteArray? {
        if (count !in 1..1_048_576 || !containsRange(stream.size, offset, count.toLong())) return null
        stream.resident?.let { return it.copyOfRange(offset.toInt(), offset.toInt() + count) }
        val result = ByteArray(count)
        var cursor = offset
        var copied = 0
        for (run in stream.runs) {
            val inside = cursor - run.logical
            if (inside !in 0 until run.count) continue
            val n = minOf(run.count - inside, (count - copied).toLong()).toInt()
            val bytes = disk.read(run.offset + inside, n) ?: return null
            bytes.copyInto(result, copied)
            copied += n
            cursor += n
            if (copied == count) return result
        }
        return null
    }
}

private fun ByteArray.ntU(at: Int, count: Int): Long = (0 until count).fold(0L) { value, i ->
    value or ((this[at + i].toLong() and 255) shl (i * 8))
}
