package com.moriafly.universeplayer.lyrics

import java.text.Normalizer

/** HFS+/HFSX volume and catalog structures, Apple TN1150. Only regular data forks are read. */
internal fun scanHfsLyricDisk(disk: LyricDisk, visitor: LyricImageVisitor): Boolean {
    val header = disk.read(1024, 512) ?: return false
    val signature = header.hfsU16(0)
    if (signature != 0x482b && signature != 0x4858) return false
    val version = header.hfsU16(2)
    if (version != if (signature == 0x482b) 4 else 5) return false
    val blockSize = header.hfsU32(40)
    val blockCount = header.hfsU32(44)
    if (blockSize !in 512L..(1024L * 1024) || blockSize and (blockSize - 1) != 0L ||
        blockCount !in 1..disk.size / blockSize) return false
    val fs = HfsLyrics(disk, blockSize, blockCount)
    val catalog = fs.fork(header, 272) ?: return false
    return fs.scan(catalog, visitor)
}

private class HfsLyrics(private val disk: LyricDisk, private val block: Long, private val blocks: Long) {
    data class Fork(val length: Long, val pieces: List<Pair<Long, Long>>)
    private data class HfsFile(val parent: Long, val name: String, val fork: Fork)

    fun fork(bytes: ByteArray, offset: Int): Fork? {
        if (offset !in 0..bytes.size - 80) return null
        val length = bytes.hfsI64(offset)
        val total = bytes.hfsU32(offset + 12)
        if (length <= 0 || total !in 1..blocks || length > total * block) return null
        val pieces = ArrayList<Pair<Long, Long>>(8)
        var available = 0L
        for (i in 0..7) {
            val record = offset + 16 + 8 * i
            val start = bytes.hfsU32(record)
            val count = bytes.hfsU32(record + 4)
            if (count == 0L) break
            if (start >= blocks || count > blocks - start || count > total - available) return null
            pieces += start * block to count * block
            available += count
        }
        // Extents-overflow forks are never treated as contiguous.
        return if (length <= available * block) Fork(length, pieces) else null
    }

    private fun read(fork: Fork, offset: Long, count: Int): ByteArray? {
        if (count !in 0..1_048_576 || !containsRange(fork.length, offset, count.toLong())) return null
        val result = ByteArray(count)
        var pos = offset
        var written = 0
        for ((base, length) in fork.pieces) {
            if (pos >= length) {
                pos -= length
                continue
            }
            val step = minOf(length - pos, (count - written).toLong()).toInt()
            val bytes = disk.read(base + pos, step) ?: return null
            bytes.copyInto(result, written)
            written += step
            pos = 0
            if (written == count) return result
        }
        return null
    }

    fun scan(catalog: Fork, visitor: LyricImageVisitor): Boolean {
        val header = read(catalog, 0, 64) ?: return false
        if (header[8] != 1.toByte()) return false
        val nodeSize = header.hfsU16(32)
        val leafRecords = header.hfsU32(20)
        val first = header.hfsU32(24)
        val last = header.hfsU32(28)
        val nodeCount = header.hfsU32(36)
        if (nodeSize !in 512..32768 || nodeSize and (nodeSize - 1) != 0 || nodeCount !in 1..catalog.length / nodeSize ||
            first !in 1 until nodeCount || last !in 1 until nodeCount || leafRecords !in 1..65_536) return false
        val directories = HashMap<Long, Pair<Long, String>>()
        val files = ArrayList<HfsFile>()
        val seen = HashSet<Long>()
        var previous = 0L
        var index = first
        var recordCount = 0L
        // Bound total metadata even when the input is a huge mounted-system image.
        while (index != 0L && seen.size.toLong() * nodeSize < 32L * 1024 * 1024) {
            if (index !in 1 until nodeCount || !seen.add(index)) return false
            val node = read(catalog, index * nodeSize, nodeSize) ?: return false
            if (node[8] != (-1).toByte() || node.hfsU32(4) != previous) return false
            val entries = node.hfsU16(10)
            val upper = nodeSize - (entries + 1) * 2
            if (entries <= 0 || upper < 14 || entries.toLong() > leafRecords - recordCount) return false
            recordCount += entries
            for (entry in 1..entries) {
                val start = node.hfsU16(nodeSize - entry * 2)
                val end = node.hfsU16(nodeSize - (entry + 1) * 2)
                if (start < 14 || start > end - 10 || end > upper) return false
                val key = node.hfsU16(start)
                val parent = node.hfsU32(start + 2)
                val chars = node.hfsU16(start + 6)
                if (key != 6 + chars * 2 || chars > 255 || start + 2 + key > end - 2) return false
                val field = start + 2 + key
                if (chars == 0) continue
                val pathName = Normalizer.normalize(
                    node.copyOfRange(start + 8, start + 8 + chars * 2).toString(Charsets.UTF_16BE),
                    Normalizer.Form.NFC,
                )
                if (pathName == "." || pathName == ".." || pathName.any { it == '/' || it == '\u0000' }) continue
                when (node.hfsU16(field)) {
                    1 -> if (end - field >= 88) directories[node.hfsU32(field + 8)] = parent to pathName
                    2 -> if (end - field >= 248 && pathName.contains('.')) {
                        val modeType = node.hfsU16(field + 42) and 0xf000
                        // Some uninitialized BSD records have mode=0; explicit non-regular ones are skipped.
                        if (modeType == 0 || modeType == 0x8000) {
                            val file = fork(node, field + 88)?.takeIf { it.length <= 1_048_576 }
                            if (file != null) files += HfsFile(parent, pathName, file)
                        }
                    }
                }
            }
            previous = index
            index = node.hfsU32(0)
        }
        if (index != 0L || previous != last || recordCount != leafRecords) return false
        for (file in files) {
            val path = ArrayList<String>()
            var cnid = file.parent
            while (cnid != 2L && cnid != 1L && path.size < 32) {
                val directory = directories[cnid] ?: break
                path += directory.second
                cnid = directory.first
            }
            if (cnid != 2L && cnid != 1L) continue
            val full = (path.asReversed() + file.name).joinToString("/")
            if (!visitor.visit(full, file.fork.length) { read(file.fork, 0, file.fork.length.toInt()) }) break
        }
        return true
    }
}

private fun ByteArray.hfsU16(at: Int): Int = ((this[at].toInt() and 255) shl 8) or (this[at + 1].toInt() and 255)
private fun ByteArray.hfsU32(at: Int): Long = (hfsU16(at).toLong() shl 16) or hfsU16(at + 2).toLong()
private fun ByteArray.hfsI64(at: Int): Long = (hfsU32(at) shl 32) or hfsU32(at + 4)
