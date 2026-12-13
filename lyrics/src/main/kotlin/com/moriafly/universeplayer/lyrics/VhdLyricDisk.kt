package com.moriafly.universeplayer.lyrics

// Microsoft Virtual Hard Disk Format Specification 1.0 and [MS-VHDX] §§ 2.2, 2.5, 2.6.
// https://learn.microsoft.com/openspecs/windows_protocols/ms-vhdx/
private const val SECTOR = 512
private const val MIB = 1_048_576L
private const val MAX_BLOCKS = 1_048_576
private const val MAX_READ = 8 * 1024 * 1024

internal fun openVhdLyricDisk(input: LyricDisk, extension: String): LyricDisk? = vhdChecked {
    when (extension.removePrefix(".").lowercase()) {
        "vhd" -> openClassicVhd(input)
        "vhdx" -> openVhdx(input)
        else -> null
    }
}

private class InvalidVhd : RuntimeException()
private inline fun <T> vhdChecked(block: () -> T?): T? = try { block() } catch (_: InvalidVhd) { null }
private fun valid(ok: Boolean) { if (!ok) throw InvalidVhd() }
private fun within(total: Long, off: Long, length: Long): Boolean =
    total >= 0 && off >= 0 && length >= 0 && off <= total && length <= total - off

private fun LyricDisk.exact(off: Long, n: Int): ByteArray {
    valid(n in 0..MAX_READ && within(size, off, n.toLong()))
    return read(off, n)?.takeIf { it.size == n } ?: throw InvalidVhd()
}

private fun ByteArray.stringAt(off: Int, value: String): Boolean =
    off >= 0 && off <= size - value.length && value.indices.all { (this[off + it].toInt() and 255) == value[it].code }

private fun ByteArray.num(off: Int, n: Int, little: Boolean): Long {
    valid(off >= 0 && off <= size - n)
    var value = 0L
    repeat(n) { i ->
        val j = if (little) off + n - i - 1 else off + i
        value = (value shl 8) or (this[j].toLong() and 255L)
    }
    return value
}

private fun ByteArray.be(off: Int, n: Int): Long = num(off, n, false)
private fun ByteArray.le(off: Int, n: Int): Long = num(off, n, true)

private fun ByteArray.vhdChecksum(off: Int): Boolean {
    var sum = 0
    for (i in indices) if (i !in off until off + 4) sum += this[i].toInt() and 255
    return be(off, 4) == (sum.inv().toLong() and 0xffffffffL)
}

private val crcTable = IntArray(256) { index ->
    var value = index
    repeat(8) { value = (value ushr 1) xor (if (value and 1 == 1) 0x82f63b78.toInt() else 0) }
    value
}

private fun ByteArray.vhdxChecksum(): Boolean {
    var crc = -1
    for (i in indices) {
        val b = if (i in 4..7) 0 else this[i].toInt() and 255
        crc = (crc ushr 8) xor crcTable[(crc xor b) and 255]
    }
    return le(4, 4) == (crc.inv().toLong() and 0xffffffffL)
}

private fun powerOfTwo(n: Long): Boolean = n > 0 && n and (n - 1) == 0L
private fun ceilCount(n: Long, divisor: Long): Long = if (n == 0L) 0L else 1L + (n - 1) / divisor

private data class Extent(val from: Long, val length: Long) {
    val end: Long get() = from + length
}
private fun overlaps(a: Extent, b: Extent): Boolean = a.from < b.end && b.from < a.end

private fun verifyPayloads(blocks: LongArray, payloadLength: Long, structures: List<Extent>) {
    val sorted = blocks.copyOf().apply { sort() }
    var lastEnd = 0L
    for (at in sorted) {
        if (at < 0) continue
        valid(at >= lastEnd)
        val region = Extent(at, payloadLength)
        valid(structures.none { overlaps(it, region) })
        lastEnd = region.end
    }
}

private fun openClassicVhd(input: LyricDisk): LyricDisk? {
    if (input.size < SECTOR * 2L) return null
    val footerAt = input.size - SECTOR
    val footer = input.exact(footerAt, SECTOR)
    if (!footer.stringAt(0, "conectix") || !footer.vhdChecksum(64) || footer.be(12, 4) != 0x10000L) return null
    val virtual = footer.be(48, 8)
    val footerType = footer.be(60, 4)
    if (virtual <= 0 || virtual % SECTOR != 0L || virtual > (2L shl 40)) return null
    if (footerType == 2L) {
        if (footer.be(16, 8) != -1L || virtual != footerAt) return null
        return object : LyricDisk {
            override val size = virtual
            override fun read(offset: Long, count: Int): ByteArray? = vhdChecked {
                if (!within(size, offset, count.toLong()) || count > MAX_READ) return@vhdChecked null
                input.exact(offset, count)
            }
        }
    }
    if (footerType != 3L) return null // Differencing VHD must not resolve its parent.
    val headerAt = footer.be(16, 8)
    if (headerAt < SECTOR || headerAt % SECTOR != 0L || !within(footerAt, headerAt, 1024L)) return null
    val header = input.exact(headerAt, 1024)
    if (!header.stringAt(0, "cxsparse") || !header.vhdChecksum(36) ||
        header.be(8, 8) != -1L || header.be(24, 4) != 0x10000L
    ) return null
    val tableAt = header.be(16, 8)
    val totalEntries = header.be(28, 4)
    val blockSize = header.be(32, 4)
    if (!powerOfTwo(blockSize) || blockSize !in SECTOR.toLong()..(256 * MIB)) return null
    val active = ceilCount(virtual, blockSize)
    if (active !in 1..MAX_BLOCKS.toLong() || totalEntries !in active..MAX_BLOCKS.toLong() ||
        tableAt < SECTOR || tableAt % SECTOR != 0L
    ) return null
    val tableStorage = ceilCount(totalEntries * 4, SECTOR.toLong()) * SECTOR
    val structures = listOf(Extent(0, SECTOR.toLong()), Extent(headerAt, 1024), Extent(tableAt, tableStorage), Extent(footerAt, SECTOR.toLong()))
    if (!within(footerAt, tableAt, tableStorage) || overlaps(structures[1], structures[2])) return null
    val bitmapSize = ceilCount(ceilCount(blockSize / SECTOR, 8), SECTOR.toLong()) * SECTOR
    val table = input.exact(tableAt, (totalEntries * 4).toInt())
    val blocks = LongArray(active.toInt()) { -1L }
    repeat(totalEntries.toInt()) { i ->
        val sector = table.be(i * 4, 4)
        if (sector != 0xffffffffL) {
            valid(i < blocks.size)
            val start = sector * SECTOR
            valid(within(footerAt, start, blockSize + bitmapSize))
            blocks[i] = start
        }
    }
    verifyPayloads(blocks, blockSize + bitmapSize, structures)
    return SparseVhdDisk(input, virtual, blockSize, blocks, bitmapSize.toInt())
}

private class SparseVhdDisk(
    private val input: LyricDisk,
    override val size: Long,
    private val blockSize: Long,
    private val blocks: LongArray,
    private val bitmapSize: Int = 0,
) : LyricDisk {
    override fun read(offset: Long, count: Int): ByteArray? = vhdChecked {
        if (count !in 0..MAX_READ || !within(size, offset, count.toLong())) return@vhdChecked null
        val out = ByteArray(count)
        var dst = 0
        while (dst < count) {
            val virtual = offset + dst
            val block = (virtual / blockSize).toInt()
            val withinBlock = virtual % blockSize
            val length = minOf(count - dst.toLong(), blockSize - withinBlock).toInt()
            val mapped = blocks[block]
            if (mapped >= 0) {
                if (bitmapSize == 0) {
                    input.exact(mapped + withinBlock, length).copyInto(out, dst)
                } else {
                    val bitmap = input.exact(mapped, bitmapSize)
                    val raw = mapped + bitmapSize
                    var consumed = 0
                    while (consumed < length) {
                        val at = withinBlock + consumed
                        val sector = (at / SECTOR).toInt()
                        fun populated(i: Int) = bitmap[i / 8].toInt() and (0x80 ushr (i % 8)) != 0
                        var piece = minOf(length - consumed, SECTOR - (at % SECTOR).toInt())
                        val present = populated(sector)
                        var nextSector = sector + 1
                        while (consumed + piece < length && populated(nextSector) == present) {
                            piece += minOf(length - consumed - piece, SECTOR)
                            nextSector++
                        }
                        if (present) input.exact(raw + at, piece).copyInto(out, dst + consumed)
                        consumed += piece
                    }
                }
            }
            dst += length
        }
        out
    }
}

private class DiskGuid(display: String) {
    private val raw: ByteArray
    init {
        val bytes = display.replace("-", "").chunked(2).map { it.toInt(16).toByte() }
        raw = (bytes.subList(0, 4).reversed() + bytes.subList(4, 6).reversed() +
            bytes.subList(6, 8).reversed() + bytes.subList(8, 16)).toByteArray()
    }
    fun at(bytes: ByteArray, offset: Int): Boolean =
        offset in 0..bytes.size - 16 && raw.indices.all { raw[it] == bytes[offset + it] }
}

private val batId = DiskGuid("2DC27766-F623-4200-9D64-115E9BFD4A08")
private val metadataId = DiskGuid("8B7CA206-4790-4B9A-B8FE-575F050F886E")
private val paramsId = DiskGuid("CAA16737-FA36-4D43-B3B6-33F0AA44E76B")
private val sizeId = DiskGuid("2FA54224-CD1B-4876-B211-5DBED83BF4B8")
private val diskId = DiskGuid("BECA12AB-B2E6-4523-93EF-C309E000C746")
private val logicalId = DiskGuid("8141BF1D-A96F-4709-BA47-F233A8FAAB5F")
private val physicalId = DiskGuid("CDA348C7-445D-4471-9CC9-E9885251C556")
private val parentId = DiskGuid("A8D35F2D-B30B-454D-ABF7-D3D84834AB0C")

private data class VhdxHeader(val sequence: Long, val dirty: Boolean, val log: Extent?)
private data class VhdxRegions(val metadata: Extent, val bat: Extent, val all: List<Extent>)

private fun LyricDisk.vhdxHeader(offset: Long): VhdxHeader? = vhdChecked {
    val header = exact(offset, 4096)
    if (!header.stringAt(0, "head") || !header.vhdxChecksum() || header.le(64, 2) != 0L ||
        header.le(66, 2) != 1L
    ) return@vhdChecked null
    val logLength = header.le(68, 4)
    val logOffset = header.le(72, 8)
    if (logLength % MIB != 0L || logLength > 512 * MIB ||
        (logLength > 0 && (logOffset < MIB || logOffset % MIB != 0L || !within(size, logOffset, logLength)))
    ) return@vhdChecked null
    VhdxHeader(header.le(8, 8), (48..63).any { header[it] != 0.toByte() },
        if (logLength > 0) Extent(logOffset, logLength) else null)
}

private fun LyricDisk.vhdxRegions(offset: Long, log: Extent?): VhdxRegions? = vhdChecked {
    val table = exact(offset, 65_536)
    if (!table.stringAt(0, "regi") || !table.vhdxChecksum()) return@vhdChecked null
    val count = table.le(8, 4)
    if (count !in 2..2047) return@vhdChecked null
    var metadata: Extent? = null
    var bat: Extent? = null
    val all = ArrayList<Extent>()
    val seen = HashSet<List<Byte>>()
    repeat(count.toInt()) { i ->
        val p = 16 + i * 32
        valid(seen.add(table.slice(p until p + 16)))
        val offsetAt = table.le(p + 16, 8)
        val length = table.le(p + 24, 4)
        val required = table.le(p + 28, 4)
        valid(offsetAt >= MIB && offsetAt % MIB == 0L && length >= MIB && length % MIB == 0L &&
            within(size, offsetAt, length) && required in 0..1)
        val region = Extent(offsetAt, length)
        valid(log == null || !overlaps(log, region))
        if (batId.at(table, p)) bat = region
        else if (metadataId.at(table, p)) metadata = region
        else valid(required == 0L)
        all.add(region)
    }
    val ordered = all.sortedBy { it.from }
    valid(ordered.zipWithNext().none { (a, b) -> overlaps(a, b) })
    VhdxRegions(metadata ?: return@vhdChecked null, bat ?: return@vhdChecked null, ordered)
}

private fun openVhdx(input: LyricDisk): LyricDisk? {
    if (input.size < MIB || !input.exact(0, 8).stringAt(0, "vhdxfile")) return null
    val a = input.vhdxHeader(65_536)
    val b = input.vhdxHeader(131_072)
    if (a != null && b != null && a.sequence == b.sequence && a != b) return null
    val header = when {
        a == null -> b
        b == null -> a
        java.lang.Long.compareUnsigned(a.sequence, b.sequence) >= 0 -> a
        else -> b
    } ?: return null
    if (header.dirty) return null // Metadata might require replay. Never write or expose the stale view.
    val primary = input.vhdxRegions(196_608, header.log)
    val backup = input.vhdxRegions(262_144, header.log)
    if (primary != null && backup != null && primary != backup) return null
    val regions = primary ?: backup ?: return null
    val metadata = input.exact(regions.metadata.from, 65_536)
    if (!metadata.stringAt(0, "metadata")) return null
    val count = metadata.le(10, 2).toInt()
    if (count !in 3..2047) return null
    var params: ByteArray? = null
    var diskSize: Long? = null
    var sector: Long? = null
    val items = ArrayList<Extent>()
    val seen = HashSet<List<Byte>>()
    repeat(count) { i ->
        val p = 32 + 32 * i
        valid(seen.add(metadata.slice(p until p + 16)))
        val off = metadata.le(p + 16, 4)
        val n = metadata.le(p + 20, 4)
        val flags = metadata.le(p + 24, 4)
        valid(off >= 65_536L && n > 0 && within(regions.metadata.length, off, n) && flags in 0..7)
        items.add(Extent(off, n))
        when {
            parentId.at(metadata, p) -> return null
            paramsId.at(metadata, p) -> {
                valid(n == 8L)
                params = input.exact(regions.metadata.from + off, 8)
            }
            sizeId.at(metadata, p) -> {
                valid(n == 8L)
                diskSize = input.exact(regions.metadata.from + off, 8).le(0, 8)
            }
            logicalId.at(metadata, p) -> {
                valid(n == 4L)
                sector = input.exact(regions.metadata.from + off, 4).le(0, 4)
            }
            physicalId.at(metadata, p) -> valid(n == 4L)
            diskId.at(metadata, p) -> valid(n == 16L)
            else -> valid(flags and 4 == 0L)
        }
    }
    valid(items.sortedBy { it.from }.zipWithNext().none { (x, y) -> overlaps(x, y) })
    val fileParams = params ?: return null
    val virtual = diskSize ?: return null
    val logical = sector ?: return null
    val blockSize = fileParams.le(0, 4)
    val flags = fileParams.le(4, 4)
    if (flags !in 0..1 || !powerOfTwo(blockSize) || blockSize !in MIB..(256 * MIB) ||
        logical !in setOf(512L, 4096L) || virtual <= 0L || virtual % logical != 0L || virtual > (64L shl 40)
    ) return null
    val countBlocks = ceilCount(virtual, blockSize)
    val chunk = (1L shl 23) * logical / blockSize
    if (countBlocks !in 1..MAX_BLOCKS.toLong() || !powerOfTwo(chunk)) return null
    val batCount = countBlocks + (countBlocks - 1) / chunk
    if (batCount * 8 > regions.bat.length || batCount * 8 > MAX_READ) return null
    val bat = input.exact(regions.bat.from, (batCount * 8).toInt())
    val blocks = LongArray(countBlocks.toInt()) { -1 }
    for (i in blocks.indices) {
        val index = i.toLong() + i / chunk
        val entry = bat.le((index * 8).toInt(), 8)
        valid(entry >= 0L && (entry and 0xffff8L) == 0L)
        when (entry and 7) {
            0L, 1L, 2L, 3L -> Unit // Undefined/unmapped blocks safely return zeros.
            6L -> {
                val offset = entry and -MIB
                valid(offset >= MIB && within(input.size, offset, blockSize))
                blocks[i] = offset
            }
            else -> return null // Reserved or partially-present/differencing.
        }
        if ((i + 1L) % chunk == 0L && i < blocks.lastIndex) {
            // Standalone VHDX must not use interleaved sector bitmap entries.
            valid(bat.le(((index + 1) * 8).toInt(), 8) == 0L)
        }
    }
    verifyPayloads(blocks, blockSize, regions.all + listOfNotNull(header.log))
    return SparseVhdDisk(input, virtual, blockSize, blocks)
}
