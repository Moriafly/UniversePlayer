package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded Arrow IPC file reader for the scalar columns used by Feather V2 lyric tables. */
internal fun readFeatherLyricSheets(file: File): List<LyricSheet> = try {
    RandomAccessFile(file, "r").use { input ->
        val length = input.length()
        require(length in 24..512L * 1024 * 1024)
        if (input.arrowBytes(0, 4).contentEquals("FEA1".encodeToByteArray())) {
            return@use listOf(readFeatherV1(input, length, file.nameWithoutExtension))
        }
        val magic = "ARROW1".encodeToByteArray()
        require(input.arrowBytes(0, magic.size).contentEquals(magic))
        require(input.arrowBytes(length - magic.size, magic.size).contentEquals(magic))
        val footerSize = ArrowFb(input.arrowBytes(length - magic.size - 4, 4)).i32(0)
        val footerPosition = length - magic.size - 4 - footerSize
        require(footerSize in 12..4_194_304 && footerPosition >= 8)
        val fb = ArrowFb(input.arrowBytes(footerPosition, footerSize))
        val footer = fb.root()
        val schema = fb.child(footer, 1)
        require(fb.u16At(schema, 0) == 0) // Little-endian IPC only.
        require(fb.vector(footer, 2, 24).second == 0) // No dictionary-encoded columns.
        val (fieldData, fieldCount) = fb.vector(schema, 1, 4)
        require(fieldCount in 1..64)
        val fields = List(fieldCount) { index ->
            val table = fb.pointer(fieldData + index * 4)
            require(fb.slot(table, 4) == 0 && fb.vector(table, 5, 4).second == 0)
            val name = fb.string(table, 0).also { require(it.length in 1..512) }
            val type = fb.u8At(table, 2)
            val options = fb.childOrZero(table, 3)
            when (type) {
                2 -> {
                    val bits = fb.i32At(options, 0)
                    require(bits in setOf(8, 16, 32, 64))
                    ArrowField(name, type, bits / 8, fb.u8At(options, 1) != 0)
                }
                3 -> {
                    val precision = fb.u16At(options, 0)
                    require(precision == 1 || precision == 2) // Single / double.
                    ArrowField(name, type, if (precision == 1) 4 else 8)
                }
                4, 5, 6, 19, 20 -> ArrowField(name, type)
                else -> error("Unsupported Arrow field")
            }
        }
        val records = mutableListOf(fields.map { it.name })
        var bufferBudget = 24 * 1024 * 1024
        val (blocks, count) = fb.vector(footer, 3, 24)
        require(count in 1..256)
        for (batch in 0 until count) {
            val block = blocks + batch * 24
            val position = fb.i64(block)
            val metaLength = fb.i32(block + 8)
            val bodyLength = fb.i64(block + 16)
            require(position in 8 until footerPosition && metaLength in 8..4_194_304)
            require(bodyLength in 0..(footerPosition - position - metaLength))
            val framed = input.arrowBytes(position, metaLength)
            val head = ArrowFb(framed)
            val continuation = head.i32(0) == -1
            val prefix = if (continuation) 8 else 4
            val messageSize = head.i32(prefix - 4)
            require(messageSize in 4..(metaLength - prefix))
            val message = ArrowFb(framed, prefix, prefix + messageSize)
            val table = message.root()
            require(message.u8At(table, 1) == 3 && message.i64At(table, 3) == bodyLength)
            val record = message.child(table, 2)
            val rows = message.i64At(record, 0)
            require(rows in 0..20_000 && (records.size + rows) * fields.size <= 250_000)
            val n = rows.toInt()
            val (nodeData, nodeCount) = message.vector(record, 1, 16)
            val (bufferData, bufferCount) = message.vector(record, 2, 16)
            require(nodeCount == fieldCount && bufferCount == fields.sumOf { it.bufferCount })
            val compression = message.childOrZero(record, 3)
            if (compression != 0) {
                // BodyCompression(codec: LZ4_FRAME, method: BUFFER).
                require(message.u8At(compression, 0) == 0 && message.u8At(compression, 1) == 0)
            }
            var buffer = 0
            val bodyStart = position + metaLength
            fun readBuffer(): ByteArray {
                val descriptor = bufferData + buffer++ * 16
                val offset = message.i64(descriptor)
                val size = message.i64(descriptor + 8)
                require(offset in 0..bodyLength && size in 0..minOf(bodyLength - offset, 8L * 1024 * 1024))
                if (size == 0L) return ByteArray(0)
                require(size <= bufferBudget.toLong())
                val packed = input.arrowBytes(bodyStart + offset, size.toInt())
                val actual = if (compression == 0) packed else unpackArrowLz4(packed, bufferBudget)
                bufferBudget -= actual.size
                require(bufferBudget >= 0)
                return actual
            }
            val columns = fields.mapIndexed { index, field ->
                val node = nodeData + index * 16
                require(message.i64(node) == rows)
                val nullCount = message.i64(node + 8)
                require(nullCount in 0..rows)
                val validity = readBuffer()
                require(if (validity.isEmpty()) nullCount == 0L else validity.size >= (n + 7) / 8)
                val first = readBuffer()
                val values = if (field.bufferCount == 3) readBuffer() else first
                field.decode(n, validity, first, values)
            }
            repeat(n) { row -> records += columns.map { it[row] } }
        }
        if (records.size <= 1) emptyList() else listOf(LyricSheet(file.nameWithoutExtension, records))
    }
} catch (_: Exception) {
    emptyList()
}

// Feather V1 precedes Arrow IPC and stores aligned primitive array buffers by column.
private fun readFeatherV1(input: RandomAccessFile, length: Long, name: String): LyricSheet {
    require(input.arrowBytes(length - 4, 4).contentEquals("FEA1".encodeToByteArray()))
    val footerSize = ArrowFb(input.arrowBytes(length - 8, 4)).i32(0)
    val footerPosition = length - 8 - footerSize
    require(footerSize in 12..4_194_304 && footerPosition >= 4)
    val metadata = ArrowFb(input.arrowBytes(footerPosition, footerSize))
    val table = metadata.root()
    val rows = metadata.i64At(table, 1)
    val (entries, count) = metadata.vector(table, 2, 4)
    val version = metadata.i32At(table, 3)
    require(version in 0..2 && count in 1..64 && rows in 1..20_000 && rows * count <= 250_000)
    val n = rows.toInt()
    fun padded(size: Int) = if (version < 2) size else (size + 7) and -8
    var budget = 24 * 1024 * 1024
    val headers = mutableListOf<String>()
    val columns = List(count) { index ->
        val column = metadata.pointer(entries + index * 4)
        val fieldName = metadata.string(column, 0).also { require(it.length in 1..512) }
        val array = metadata.child(column, 1)
        require(metadata.u8At(column, 2) == 0 && metadata.u8At(array, 1) == 0)
        val type = metadata.u8At(array, 0)
        val field = when (type) {
            0 -> ArrowField(fieldName, 6)
            in 1..4 -> ArrowField(fieldName, 2, 1 shl (type - 1), true)
            in 5..8 -> ArrowField(fieldName, 2, 1 shl (type - 5))
            9, 10 -> ArrowField(fieldName, 3, if (type == 9) 4 else 8)
            11 -> ArrowField(fieldName, 5)
            12 -> ArrowField(fieldName, 4)
            17 -> ArrowField(fieldName, 20)
            18 -> ArrowField(fieldName, 19)
            else -> error("Unsupported Feather V1 column")
        }
        val offset = metadata.i64At(array, 2)
        require(metadata.i64At(array, 3) == rows)
        val nullCount = metadata.i64At(array, 4)
        require(nullCount in 0..rows)
        val size = metadata.i64At(array, 5)
        require(offset in 4 until footerPosition && size in 1..minOf(footerPosition - offset, budget.toLong(), 8L * 1024 * 1024))
        budget -= size.toInt()
        val buffer = input.arrowBytes(offset, size.toInt())
        val nullBytes = if (nullCount == 0L) 0 else padded((n + 7) / 8)
        val offsets = if (field.bufferCount == 3) padded((n + 1) * if (field.type >= 19) 8 else 4) else 0
        val values = nullBytes + offsets
        require(values <= buffer.size)
        headers += fieldName
        field.decode(n, buffer.copyOfRange(0, nullBytes), buffer.copyOfRange(nullBytes, values), buffer.copyOfRange(values, buffer.size))
    }
    val output = ArrayList<List<String>>(n + 1)
    output.add(headers)
    repeat(n) { row -> output.add(columns.map { it[row] }) }
    return LyricSheet(name, output)
}

private fun RandomAccessFile.arrowBytes(at: Long, count: Int): ByteArray {
    require(at >= 0 && count >= 0 && at <= length() - count)
    return ByteArray(count).also { seek(at); readFully(it) }
}

private data class ArrowField(val name: String, val type: Int, val width: Int = 0, val signed: Boolean = false) {
    val bufferCount get() = if (type in setOf(4, 5, 19, 20)) 3 else 2

    fun decode(n: Int, nulls: ByteArray, first: ByteArray, values: ByteArray): List<String> {
        fun hasValue(i: Int) = nulls.isEmpty() || (nulls[i / 8].toInt() and (1 shl (i % 8))) != 0
        val valueBuffer = ByteBuffer.wrap(values).order(ByteOrder.LITTLE_ENDIAN)
        return when (type) {
            4, 5, 19, 20 -> {
                val longOffsets = type >= 19
                val step = if (longOffsets) 8 else 4
                require(first.size >= (n + 1) * step)
                val offsets = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN)
                fun getOffset(index: Int): Long = if (longOffsets) offsets.getLong(index * step)
                    else offsets.getInt(index * step).toLong()
                List(n) { i ->
                    val a = getOffset(i)
                    val b = getOffset(i + 1)
                    require(a in 0..b && b <= values.size)
                    if (hasValue(i) && (type == 5 || type == 20)) {
                        require(b - a <= 32768)
                        values.decodeToString(a.toInt(), b.toInt(), throwOnInvalidSequence = true)
                    } else ""
                }
            }
            2, 3 -> {
                require(values.size >= n * width)
                List(n) { i ->
                    if (!hasValue(i)) "" else if (type == 3) {
                        if (width == 4) {
                            valueBuffer.getFloat(i * width).takeIf { it.isFinite() }?.toString().orEmpty()
                        } else {
                            valueBuffer.getDouble(i * width).takeIf { it.isFinite() }?.toString().orEmpty()
                        }
                    } else {
                        val at = i * width
                        val number = when (width) {
                            1 -> valueBuffer.get(at).toLong()
                            2 -> valueBuffer.getShort(at).toLong()
                            4 -> valueBuffer.getInt(at).toLong()
                            else -> valueBuffer.getLong(at)
                        }
                        if (signed) number.toString() else when (width) {
                            1 -> (number and 255).toString()
                            2 -> (number and 65535).toString()
                            4 -> (number and 0xffffffffL).toString()
                            else -> number.toULong().toString()
                        }
                    }
                }
            }
            6 -> {
                require(values.size >= (n + 7) / 8)
                List(n) { i -> if (!hasValue(i)) "" else ((values[i / 8].toInt() and (1 shl (i % 8))) != 0).toString() }
            }
            else -> error("Unsupported Arrow column")
        }
    }
}

/** Only the checked FlatBuffers operations required by the IPC footer/message schema. */
private class ArrowFb(val bytes: ByteArray, private val start: Int = 0, private val limit: Int = bytes.size) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private fun bounds(at: Int, count: Int) = require(at >= start && count >= 0 && at <= limit - count)
    fun u8(at: Int): Int { bounds(at, 1); return bytes[at].toInt() and 255 }
    fun u16(at: Int): Int { bounds(at, 2); return data.getShort(at).toInt() and 65535 }
    fun i32(at: Int): Int { bounds(at, 4); return data.getInt(at) }
    fun i64(at: Int): Long { bounds(at, 8); return data.getLong(at) }
    fun pointer(at: Int): Int {
        val offset = i32(at)
        require(offset in 4..(limit - at - 4))
        return at + offset
    }
    fun root() = pointer(start)
    fun slot(table: Int, field: Int): Int {
        val vtableLong = table.toLong() - i32(table)
        require(vtableLong in start.toLong()..(limit - 4).toLong())
        val vtable = vtableLong.toInt()
        val size = u16(vtable)
        require(size >= 4 && size % 2 == 0)
        bounds(vtable, size)
        val objectSize = u16(vtable + 2)
        require(objectSize >= 4)
        bounds(table, objectSize)
        val fieldSlot = 4 + field * 2
        if (fieldSlot >= size) return 0
        val offset = u16(vtable + fieldSlot)
        if (offset == 0) return 0
        require(offset in 4 until objectSize)
        return table + offset
    }
    fun u8At(t: Int, i: Int) = slot(t, i).let { if (it == 0) 0 else u8(it) }
    fun u16At(t: Int, i: Int) = slot(t, i).let { if (it == 0) 0 else u16(it) }
    fun i32At(t: Int, i: Int) = slot(t, i).let { if (it == 0) 0 else i32(it) }
    fun i64At(t: Int, i: Int) = slot(t, i).let { if (it == 0) 0L else i64(it) }
    fun childOrZero(t: Int, i: Int) = slot(t, i).let { if (it == 0) 0 else pointer(it) }
    fun child(t: Int, i: Int) = childOrZero(t, i).also { require(it != 0) }
    fun vector(t: Int, i: Int, element: Int): Pair<Int, Int> {
        val pos = childOrZero(t, i)
        if (pos == 0) return 0 to 0
        val length = i32(pos)
        require(length in 0..((limit - pos - 4) / element))
        return (pos + 4) to length
    }
    fun string(t: Int, i: Int): String {
        val (pos, length) = vector(t, i, 1)
        require(pos >= start && length in 1..2048)
        return bytes.decodeToString(pos, pos + length, throwOnInvalidSequence = true)
    }
}

private fun unpackArrowLz4(bytes: ByteArray, budget: Int): ByteArray {
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val expected = header.long
    if (expected == -1L) return bytes.copyOfRange(8, bytes.size)
    require(expected in 0..minOf(budget, 8 * 1024 * 1024).toLong())
    require(header.int == 0x184d2204)
    fun readByte() = header.get().toInt() and 255
    val flags = readByte()
    val blockSizeCode = readByte()
    require(flags ushr 6 == 1 && flags and 3 == 0 && blockSizeCode and 0x8f == 0)
    val maxBlock = when (blockSizeCode ushr 4) {
        4 -> 64 * 1024
        5 -> 256 * 1024
        6 -> 1 * 1024 * 1024
        7 -> 4 * 1024 * 1024
        else -> error("Unknown LZ4 block size")
    }
    if (flags and 8 != 0) require(header.long == expected)
    val checksumPosition = header.position()
    require(readByte() == (arrowXxh32(bytes, 12, checksumPosition) ushr 8 and 255))
    val output = ByteArray(expected.toInt())
    var written = 0
    while (true) {
        val descriptor = header.int
        if (descriptor == 0) break
        val blockLength = descriptor and Int.MAX_VALUE
        val blockStart = header.position()
        require(blockLength in 1..minOf(maxBlock, header.remaining()))
        val blockEnd = blockStart + blockLength
        val outputStart = written
        if (descriptor < 0) {
            require(blockLength <= output.size - written)
            header.get(output, written, blockLength)
            written += blockLength
        } else {
            val historyStart = if (flags and 32 != 0) written else 0
            val maxWrite = minOf(output.size, written + maxBlock)
            fun fromBlock(): Int {
                require(header.position() < blockEnd)
                return readByte()
            }
            fun runLength(nibble: Int): Int {
                var length = nibble
                if (nibble == 15) {
                    do {
                        val more = fromBlock()
                        length += more
                        require(length <= maxBlock)
                    } while (more == 255)
                }
                return length
            }
            while (header.position() < blockEnd) {
                val token = fromBlock()
                val literals = runLength(token ushr 4)
                require(literals <= blockEnd - header.position() && literals <= maxWrite - written)
                header.get(output, written, literals)
                written += literals
                if (header.position() == blockEnd) break
                val distance = fromBlock() or (fromBlock() shl 8)
                val match = runLength(token and 15) + 4
                require(distance in 1..(written - historyStart) && match <= maxWrite - written)
                repeat(match) { output[written] = output[written - distance]; written++ }
            }
        }
        require(written - outputStart <= maxBlock)
        if (flags and 16 != 0) require(header.int == arrowXxh32(bytes, blockStart, blockEnd))
    }
    if (flags and 4 != 0) require(header.int == arrowXxh32(output, 0, output.size))
    require(written == output.size && !header.hasRemaining())
    return output
}

// xxHash32 seed 0, as specified by the LZ4 frame checksum format.
private fun arrowXxh32(bytes: ByteArray, start: Int, end: Int): Int {
    val p1 = -1640531535
    val p2 = -2048144777
    val p3 = -1028477379
    val p4 = 668265263
    val p5 = 374761393
    val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var cursor = start
    fun rotate(value: Int, bits: Int) = Integer.rotateLeft(value, bits)
    fun word(): Int = input.getInt(cursor).also { cursor += 4 }
    fun round(acc: Int) = rotate(acc + word() * p2, 13) * p1
    var hash = if (end - start >= 16) {
        var a = p1 + p2
        var b = p2
        var c = 0
        var d = -p1
        while (cursor <= end - 16) {
            a = round(a)
            b = round(b)
            c = round(c)
            d = round(d)
        }
        rotate(a, 1) + rotate(b, 7) + rotate(c, 12) + rotate(d, 18)
    } else p5
    hash += end - start
    while (cursor <= end - 4) hash = rotate(hash + word() * p3, 17) * p4
    while (cursor < end) hash = rotate(hash + (bytes[cursor++].toInt() and 255) * p5, 11) * p1
    hash = (hash xor (hash ushr 15)) * p2
    hash = (hash xor (hash ushr 13)) * p3
    return hash xor (hash ushr 16)
}
