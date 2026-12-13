package com.moriafly.universeplayer.lyrics

// MS-CFB storage; MS-DOC §2.4.1 main story piece table extraction:
// https://learn.microsoft.com/openspecs/office_file_formats/ms-doc/01d5d8c4-cf9c-4ef9-80fd-439e763cfe01
fun readBinaryWordLyrics(bytes: ByteArray): String? = boundedOffice {
    val cfb = ReadOnlyCompoundFile(bytes)
    val doc = cfb.stream("WordDocument") ?: return@boundedOffice null
    if (doc.u16(0) != 0xa5ec || doc.u16(2) < 0xc1) return@boundedOffice null
    val flags = doc.u16(10)
    if (flags and 0x8100 != 0) return@boundedOffice null
    val table = cfb.stream(if (flags and 0x200 != 0) "1Table" else "0Table") ?: return@boundedOffice null
    val fibLw = 34 + doc.u16(32) * 2
    if (doc.u16(fibLw) < 4) return@boundedOffice null
    val ccpText = doc.i32(fibLw + 14)
    val fibFc = fibLw + 2 + doc.u16(fibLw) * 4
    if (ccpText !in 1..1_048_576 || doc.u16(fibFc) <= 33) return@boundedOffice null
    var cursor = doc.i32(fibFc + 2 + 33 * 8)
    val end = table.endOf(cursor, doc.i32(fibFc + 6 + 33 * 8))
    while (cursor < end && table.u8(cursor) == 1) {
        val length = table.u16(cursor + 1)
        cursor += 3 + length
    }
    if (cursor > end - 5 || table.u8(cursor) != 2) return@boundedOffice null
    val length = table.i32(cursor + 1)
    cursor += 5
    if (length < 16 || (length - 4) % 12 != 0 || table.endOf(cursor, length) != end) return@boundedOffice null
    val count = (length - 4) / 12
    if (count > 100_000 || table.i32(cursor) != 0) return@boundedOffice null
    val pcd = cursor + (count + 1) * 4
    val output = StringBuilder()
    for (i in 0 until count) {
        val start = table.i32(cursor + i * 4)
        val limit = table.i32(cursor + (i + 1) * 4)
        if (start < 0 || limit < start) return@boundedOffice null
        if (start >= ccpText) break
        val size = minOf(limit, ccpText) - start
        val location = table.i32(pcd + i * 8 + 2)
        if (location < 0) return@boundedOffice null
        val ansi = location and 0x40000000 != 0
        val offset = if (ansi) (location and 0x3fffffff) / 2 else location
        val endOfPiece = doc.endOf(offset, size * if (ansi) 1 else 2)
        output.append(String(doc, offset, endOfPiece - offset, if (ansi) OFFICE_ANSI else Charsets.UTF_16LE))
    }
    if (output.length != ccpText) return@boundedOffice null
    cleanWordStory(output)
}

private fun cleanWordStory(source: CharSequence): String? = buildString {
    // Keep shown field results only; never evaluate field instructions.
    val fields = ArrayList<Boolean>()
    var hidden = 0
    for (c in source) {
        when (c) {
            '\u0013' -> { if (fields.size == 64) return null; fields.add(false); hidden++ }
            '\u0014' -> if (fields.isNotEmpty() && !fields.last()) { fields[fields.lastIndex] = true; hidden-- }
            '\u0015' -> if (fields.isNotEmpty() && !fields.removeAt(fields.lastIndex)) hidden--
            else -> if (hidden == 0) when (c) {
                '\r', '\n', '\u000b', '\u000c', '\u0007' -> append('\n')
                '\t' -> append('\t')
                '\u001e' -> append('\u2011')
                else -> if (!c.isISOControl() && c != '\uffff' && c != '\ufffe') append(c)
            }
        }
    }
}.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n").takeIf { it.isNotBlank() }

internal val OFFICE_ANSI = java.nio.charset.Charset.forName("windows-1252")
internal class InvalidOfficeFile : RuntimeException()
internal inline fun <T> boundedOffice(block: () -> T?): T? = try { block() } catch (_: InvalidOfficeFile) { null }

internal fun ByteArray.endOf(at: Int, size: Int): Int {
    if (at < 0 || size < 0 || at > this.size || size > this.size - at) throw InvalidOfficeFile()
    return at + size
}
internal fun ByteArray.u8(at: Int): Int { endOf(at, 1); return this[at].toInt() and 255 }
internal fun ByteArray.u16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)
internal fun ByteArray.i32(at: Int): Int = u16(at) or (u16(at + 2) shl 16)

internal class ReadOnlyCompoundFile(private val data: ByteArray) {
    private val sector: Int
    private val count: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private val directory: ByteArray
    private val rootMini: ByteArray by lazy { readRegular(directory.i32(116), sizeAt(0)) }

    init {
        if (data.size !in 512..16_777_216 || data.i32(0) != 0xe011cfd0.toInt() ||
            data.i32(4) != 0xe11ab1a1.toInt() || data.u16(28) != 0xfffe ||
            data.u16(32) != 6 || data.i32(56) != 4096
        ) throw InvalidOfficeFile()
        sector = when (data.u16(26) to data.u16(30)) {
            3 to 9 -> 512
            4 to 12 -> 4096
            else -> throw InvalidOfficeFile()
        }
        if (data.size % sector != 0) throw InvalidOfficeFile()
        count = data.size / sector - 1
        val fatCount = data.i32(44)
        val difatCount = data.i32(72)
        val entriesPerSector = sector / 4
        if (fatCount !in 1..minOf(count, 1024) || difatCount !in 0..64 ||
            fatCount * entriesPerSector < count
        ) throw InvalidOfficeFile()
        val ids = ArrayList<Int>(fatCount)
        for (i in 0 until 109) data.i32(76 + i * 4).takeIf { it >= 0 }?.let(ids::add)
        var difat = data.i32(68)
        val difatSeen = HashSet<Int>()
        repeat(difatCount) {
            if (!difatSeen.add(difat)) throw InvalidOfficeFile()
            val start = sectorOffset(difat)
            repeat(entriesPerSector - 1) { i -> data.i32(start + i * 4).takeIf { it >= 0 }?.let(ids::add) }
            difat = data.i32(start + sector - 4)
        }
        if (ids.size != fatCount || ids.toSet().size != ids.size) throw InvalidOfficeFile()
        fat = IntArray(fatCount * entriesPerSector)
        ids.forEachIndexed { i, id ->
            val start = sectorOffset(id)
            repeat(entriesPerSector) { j -> fat[i * entriesPerSector + j] = data.i32(start + j * 4) }
        }
        directory = readRegular(data.i32(48), null, 512 * 1024)
        if (directory.size < 128 || directory.u8(66) != 5) throw InvalidOfficeFile()
        val miniSectors = data.i32(64)
        if (miniSectors !in 0..minOf(count, 512)) throw InvalidOfficeFile()
        val mini = if (miniSectors == 0) ByteArray(0)
            else readRegular(data.i32(60), miniSectors * sector, 2 * 1024 * 1024)
        miniFat = IntArray(mini.size / 4) { mini.i32(it * 4) }
    }

    private fun sectorOffset(id: Int): Int {
        if (id !in 0 until count) throw InvalidOfficeFile()
        return (id + 1) * sector
    }

    private fun sizeAt(at: Int): Int {
        val length = directory.i32(at + 120)
        if (directory.i32(at + 124) != 0 || length !in 0..8_388_608) throw InvalidOfficeFile()
        return length
    }

    private fun readRegular(start: Int, exact: Int?, bound: Int = 8_388_608): ByteArray {
        if (exact != null && exact !in 0..bound) throw InvalidOfficeFile()
        if (exact == 0) return ByteArray(0)
        val result = java.io.ByteArrayOutputStream()
        val seen = HashSet<Int>()
        var id = start
        while (id != -2) {
            val at = sectorOffset(id)
            if (!seen.add(id)) throw InvalidOfficeFile()
            val n = minOf(sector, (exact ?: bound) - result.size())
            if (n <= 0) throw InvalidOfficeFile()
            result.write(data, at, n)
            id = fat[id]
        }
        if (exact != null && result.size() != exact) throw InvalidOfficeFile()
        return result.toByteArray()
    }

    private data class Entry(val id: Int, val name: String, val type: Int)

    private fun children(parent: Int): List<Entry> {
        val pending = ArrayDeque<Int>()
        pending.add(directory.i32(parent * 128 + 76))
        val seen = HashSet<Int>()
        val out = ArrayList<Entry>()
        while (pending.isNotEmpty()) {
            val id = pending.removeLast()
            if (id == -1) continue
            if (id !in 1 until directory.size / 128 || !seen.add(id)) throw InvalidOfficeFile()
            val pos = id * 128
            val len = directory.u16(pos + 64)
            val type = directory.u8(pos + 66)
            if (len !in 2..64 || len % 2 != 0 || type !in 1..2 || directory.u16(pos + len - 2) != 0) throw InvalidOfficeFile()
            out.add(Entry(id, String(directory, pos, len - 2, Charsets.UTF_16LE), type))
            pending.add(directory.i32(pos + 68))
            pending.add(directory.i32(pos + 72))
        }
        return out
    }

    private fun findStorage(parent: Int, name: String): Int? =
        children(parent).singleOrNull { it.type == 1 && it.name.equals(name, true) }?.id

    fun streams(storage: String): List<String> = findStorage(0, storage)?.let { id ->
        children(id).filter { it.type == 2 }.map { it.name }
    }.orEmpty()

    fun stream(name: String, storage: String? = null): ByteArray? {
        val parent = if (storage == null) 0 else findStorage(0, storage) ?: return null
        val id = children(parent).singleOrNull { it.type == 2 && it.name.equals(name, true) }?.id ?: return null
        val at = id * 128
        val size = sizeAt(at)
        var block = directory.i32(at + 116)
        if (size == 0) return ByteArray(0)
        if (size >= 4096) return readRegular(block, size)
        val out = ByteArray(size)
        val seen = HashSet<Int>()
        for (offset in 0 until size step 64) {
            if (block !in miniFat.indices || !seen.add(block)) throw InvalidOfficeFile()
            val n = minOf(64, size - offset)
            val pos = block * 64
            rootMini.copyInto(out, offset, pos, rootMini.endOf(pos, n))
            block = miniFat[block]
        }
        if (block != -2) throw InvalidOfficeFile()
        return out
    }
}
