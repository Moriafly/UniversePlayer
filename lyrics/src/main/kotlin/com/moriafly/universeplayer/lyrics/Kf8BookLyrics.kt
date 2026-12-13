package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream

private const val KF8_LIMIT = 12 * 1024 * 1024
private const val KF8_INDEX_LIMIT = 16384
private const val KF8_MISSING = -1

internal data class Kf8LyricMarkup(val charset: String, val parts: List<ByteArray>)

/** Standalone, unencrypted KF8 only. Reassembles the author flow, never raw fragment order. */
internal fun extractKf8LyricMarkup(bytes: ByteArray): Kf8LyricMarkup? = try {
    if (bytes.size !in 1024..KF8_LIMIT || !bytes.k8Magic(60, "BOOKMOBI")) null
    else Kf8Book(bytes).extract()
} catch (_: IllegalArgumentException) {
    null
}

private class Kf8Book(private val file: ByteArray) {
    private val records = file.k8U16(76)
    private val offsets: IntArray
    private val header: Int
    private val headerEnd: Int

    init {
        require(records in 2..4096 && 78 + records * 8 <= file.size)
        offsets = IntArray(records + 1) { if (it < records) file.k8Int(78 + it * 8) else file.size }
        require(offsets.first() >= 78 + records * 8)
        for (i in 0 until records) require(offsets[i] in 0..offsets[i + 1])
        header = offsets[0]
        headerEnd = offsets[1]
        require(headerEnd - header >= 264 && file.k8Magic(header + 16, "MOBI"))
        require(h(20) in 248..headerEnd - header - 16 && h(36) == 8)
        require(file.k8U16(header + 12) == 0) // Never attempt to read encrypted text.
    }

    private fun h(offset: Int) = file.k8Int(header + offset)
    private fun record(index: Int): ByteArray {
        require(index in 1 until records)
        return file.copyOfRange(offsets[index], offsets[index + 1])
    }

    fun extract(): Kf8LyricMarkup {
        val charset = when (h(28)) {
            65001 -> "UTF-8"
            1252 -> "windows-1252"
            else -> errorInput()
        }
        val text = textRecords()
        val flowCount = h(0xc4)
        require(flowCount in 0..1024)
        val textFlow = if (flowCount <= 1) text.size else {
            val fdst = record(h(0xc0))
            require(fdst.k8Magic(0, "FDST") && fdst.size >= 12 + flowCount * 8 &&
                fdst.k8Int(4) == 12 && fdst.k8Int(8) == flowCount && fdst.k8Int(12) == 0)
            var cursor = 0
            for (i in 0 until flowCount) {
                val start = fdst.k8Int(12 + i * 8)
                val end = fdst.k8Int(16 + i * 8)
                require(start == cursor && end in start..text.size)
                cursor = end
            }
            fdst.k8Int(16)
        }
        val firstIndex = file.k8U16(header + 8) + 1
        val skeletonIndex = h(0xfc)
        val fragmentIndex = h(0xf8)
        require(skeletonIndex in firstIndex until records && fragmentIndex != skeletonIndex &&
            (fragmentIndex == KF8_MISSING || fragmentIndex in firstIndex until records))
        val skeletons = index(skeletonIndex, setOf(1, 6)).map { row ->
            val field = row.values[6] ?: errorInput()
            val counts = row.values[1] ?: errorInput()
            require(field.size >= 2 && field.size % 2 == 0 && field.indices.all { field[it] == field[it % 2] })
            require(counts.isNotEmpty() && counts.all { it == counts[0] })
            K8Skeleton(counts.first(), field[0], field[1])
        }
        val fragments = if (fragmentIndex == KF8_MISSING) emptyList() else index(fragmentIndex, setOf(3, 4, 6)).map { row ->
            val field = row.values[6] ?: errorInput()
            require(field.size == 2 && row.key.isNotEmpty() && row.key.all { it in '0'..'9' })
            K8Fragment(row.key.toIntOrNull() ?: errorInput(), row.values[3]?.singleOrNull() ?: errorInput(),
                row.values[4]?.singleOrNull() ?: errorInput(), field[0], field[1])
        }
        require(skeletons.isNotEmpty() && skeletons.size <= 1024)
        var fragmentIndexInFlow = 0
        var physicalEnd = 0
        var work = 0
        val parts = skeletons.mapIndexed { document, skeleton ->
            require(skeleton.start >= physicalEnd && skeleton.start < textFlow && skeleton.size in 1..textFlow - skeleton.start)
            require(skeleton.fragments in 0..fragments.size - fragmentIndexInFlow)
            val part = ByteArrayOutputStream(minOf(skeleton.size, 65536))
            var skeletonCursor = 0
            var physical = skeleton.start + skeleton.size
            var added = 0
            repeat(skeleton.fragments) {
                val fragment = fragments[fragmentIndexInFlow++]
                require(fragment.document == document && fragment.size in 1..textFlow - physical)
                require(fragment.position >= skeleton.start && fragment.position - skeleton.start >= added)
                val position = fragment.position - skeleton.start - added
                require(position in skeletonCursor..skeleton.size)
                part.write(text, skeleton.start + skeletonCursor, position - skeletonCursor)
                part.write(text, physical, fragment.size)
                physical += fragment.size
                added += fragment.size
                skeletonCursor = position
            }
            part.write(text, skeleton.start + skeletonCursor, skeleton.size - skeletonCursor)
            physicalEnd = physical
            work += part.size()
            require(work <= KF8_LIMIT)
            part.toByteArray()
        }
        require(fragmentIndexInFlow == fragments.size)
        return Kf8LyricMarkup(charset, parts)
    }

    private fun textRecords(): ByteArray {
        val compression = file.k8U16(header)
        val length = h(4)
        val count = file.k8U16(header + 8)
        val recordSize = file.k8U16(header + 10)
        val flags = file.k8U16(header + 0xf2)
        require(compression in 1..2 && length in 1..KF8_LIMIT &&
            count in 1 until records && recordSize in 1..16384)
        val output = ByteArrayOutputStream(minOf(length, 65536))
        for (i in 1..count) {
            val start = offsets[i]
            var end = offsets[i + 1]
            var extras = flags ushr 1
            while (extras > 0) {
                if (extras and 1 != 0) {
                    var cursor = end
                    var total = 0
                    for (index in 0..3) {
                        require(cursor > start)
                        val b = file[--cursor].toInt() and 255
                        total = total or ((b and 127) shl (index * 7))
                        if (b and 128 != 0) break
                        require(index != 3)
                    }
                    require(total in end - cursor..end - start)
                    end -= total
                }
                extras = extras ushr 1
            }
            if (flags and 1 != 0) {
                require(end > start)
                end -= (file[end - 1].toInt() and 3) + 1
            }
            require(end >= start)
            val decoded = if (compression == 1) {
                require(end - start <= recordSize)
                file.copyOfRange(start, end)
            } else decompress(file, start, end, recordSize)
            require(decoded.size + output.size() <= length + recordSize)
            output.write(decoded)
        }
        require(output.size() >= length)
        return output.toByteArray().copyOf(length)
    }

    private fun index(index: Int, retain: Set<Int>): List<K8Row> {
        val metadata = record(index)
        require(metadata.k8Magic(0, "INDX") && metadata.size >= 64)
        val begin = metadata.k8Int(4)
        val pages = metadata.k8Int(24)
        val expectedRows = metadata.k8Int(36)
        require(begin in 52..metadata.size - 12 && metadata.k8Magic(begin, "TAGX") &&
            pages in 1..minOf(256, records - index - 1) && expectedRows in 1..KF8_INDEX_LIMIT)
        val size = metadata.k8Int(begin + 4)
        val controls = metadata.k8Int(begin + 8)
        require(size in 16..minOf(metadata.size - begin, 256) && size % 4 == 0 && controls in 1..8)
        val tags = (12 until size step 4).map {
            val off = begin + it
            K8Tag(metadata.k8Byte(off), metadata.k8Byte(off + 1), metadata.k8Byte(off + 2), metadata.k8Byte(off + 3) == 1)
        }
        val rows = ArrayList<K8Row>(expectedRows)
        for (page in index + 1..index + pages) {
            val data = record(page)
            require(data.k8Magic(0, "INDX") && data.size >= 52)
            val table = data.k8Int(20)
            val entries = data.k8Int(24)
            val dataStart = data.k8Int(4)
            require(table in dataStart..data.size - 4 && dataStart >= 52 && data.k8Magic(table, "IDXT") &&
                entries in 1..minOf((data.size - table - 4) / 2, expectedRows - rows.size))
            for (i in 0 until entries) {
                val a = data.k8U16(table + 4 + 2 * i)
                val b = if (i + 1 < entries) data.k8U16(table + 6 + 2 * i) else table
                require(a in dataStart until b && b <= table)
                val keyLength = data.k8Byte(a)
                val flags = a + 1 + keyLength
                require(flags + controls <= b)
                val key = String(data, a + 1, keyLength, Charsets.US_ASCII)
                val row = K8Varint(data, flags + controls, b)
                val active = mutableListOf<K8Active>()
                var control = 0
                for (tag in tags) {
                    if (tag.end) { ++control; continue }
                    require(control < controls && tag.mask > 0 && tag.width in 1..8)
                    val hit = data.k8Byte(flags + control) and tag.mask
                    if (hit == 0) continue
                    if (hit == tag.mask && Integer.bitCount(tag.mask) > 1) {
                        val bytes = row.read()
                        require(bytes in 1..64)
                        active += K8Active(tag, 0, bytes)
                    } else {
                        active += K8Active(tag, (hit ushr Integer.numberOfTrailingZeros(tag.mask)) * tag.width, 0)
                    }
                }
                val values = mutableMapOf<Int, List<Int>>()
                for (field in active) {
                    val numbers = if (field.bytes == 0) {
                        require(field.items in 1..64)
                        List(field.items) { row.read() }
                    } else {
                        require(field.bytes <= row.remaining)
                        val boundary = row.pos + field.bytes
                        buildList {
                            while (row.pos < boundary) add(row.read())
                            require(row.pos == boundary)
                        }
                    }
                    if (field.tag.id in retain) require(values.put(field.tag.id, numbers) == null)
                }
                rows += K8Row(key, values)
            }
        }
        require(rows.size == expectedRows)
        return rows
    }
}

private data class K8Skeleton(val fragments: Int, val start: Int, val size: Int)
private data class K8Fragment(val position: Int, val document: Int, val sequence: Int, val start: Int, val size: Int)
private data class K8Row(val key: String, val values: Map<Int, List<Int>>)
private data class K8Tag(val id: Int, val width: Int, val mask: Int, val end: Boolean)
private data class K8Active(val tag: K8Tag, val items: Int, val bytes: Int)
private class K8Varint(private val data: ByteArray, var pos: Int, private val end: Int) {
    val remaining: Int get() = end - pos
    fun read(): Int {
        var value = 0L
        repeat(5) {
            require(pos < end)
            val byte = data.k8Byte(pos++)
            value = (value shl 7) or (byte and 127).toLong()
            require(value <= Int.MAX_VALUE)
            if (byte and 128 != 0) return value.toInt()
        }
        errorInput()
    }
}

private fun decompress(data: ByteArray, start: Int, end: Int, size: Int): ByteArray {
    val out = ByteArray(size)
    var read = start
    var write = 0
    while (read < end) {
        val current = data.k8Byte(read++)
        when (current) {
            in 1..8 -> {
                require(current <= end - read && current <= size - write)
                data.copyInto(out, write, read, read + current)
                read += current
                write += current
            }
            in 128..191 -> {
                require(read < end)
                val code = (current shl 8) or data.k8Byte(read++)
                val delta = (code ushr 3) and 2047
                val count = (code and 7) + 3
                require(delta in 1..write && count <= size - write)
                repeat(count) { out[write] = out[write - delta]; write++ }
            }
            in 192..255 -> {
                require(size - write >= 2)
                out[write++] = 32
                out[write++] = (current xor 128).toByte()
            }
            else -> { require(write < size); out[write++] = current.toByte() }
        }
    }
    return out.copyOf(write)
}

private fun ByteArray.k8Magic(at: Int, signature: String): Boolean =
    at >= 0 && at <= size - signature.length && signature.indices.all { k8Byte(at + it) == signature[it].code }
private fun ByteArray.k8Byte(at: Int): Int = this[at].toInt() and 255
private fun ByteArray.k8U16(at: Int): Int {
    require(at in 0..size - 2)
    return (k8Byte(at) shl 8) or k8Byte(at + 1)
}
private fun ByteArray.k8Int(at: Int): Int {
    require(at in 0..size - 4)
    return (k8U16(at) shl 16) or k8U16(at + 2)
}
private fun errorInput(): Nothing = throw IllegalArgumentException("Invalid KF8 lyric publication")
