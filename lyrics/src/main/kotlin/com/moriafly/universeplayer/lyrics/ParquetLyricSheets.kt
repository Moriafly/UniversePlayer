package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream

/** Projects flat lyric columns from a local Parquet file, independently of Hadoop or Arrow. */
internal fun readParquetLyricSheets(file: File): List<LyricSheet> = try {
    if (!file.isFile) emptyList() else RandomAccessFile(file, "r").use { ParquetLyrics(it).read() }
} catch (_: Exception) {
    emptyList()
}

private const val MAX_FOOTER = 16 * 1024 * 1024
private const val MAX_PAGE = 16 * 1024 * 1024
private const val MAX_HEADER = 64 * 1024L
private const val MAX_ROWS = 25_000
private const val MAX_CELL = 65_536
private const val MAX_TEXT = 2_000_000
private const val MAX_COLUMNS = 24
private const val MAX_PAGE_VALUES = 1_000_000
private const val MAX_PAGES = 20_000
private const val MAX_DECODED_BYTES = 160L * 1024 * 1024

private data class PqSchema(var type: Int = -1, var repetition: Int = -1, var name: String = "", var children: Int = 0)
private data class PqChunk(
    var type: Int = -1, var path: List<String> = emptyList(), var codec: Int = -1, var entries: Long = -1,
    var compressedSize: Long = -1, var dataOffset: Long = -1, var dictionaryOffset: Long = -1,
    var external: Boolean = false,
)
private data class PqGroup(var rows: Long = -1, var columns: List<PqChunk> = emptyList())
private data class PqPage(
    var type: Int = -1, var raw: Int = -1, var packed: Int = -1, var values: Int = -1,
    var mode: Int = -1, var definitionEncoding: Int = -1, var repetitionEncoding: Int = -1,
    var nulls: Int = -1, var rows: Int = -1, var definitionBytes: Int = -1,
    var repetitionBytes: Int = -1, var compressed: Boolean = true, var crc: Int? = null,
)

private class ParquetLyrics(private val file: RandomAccessFile) {
    private val magic = byteArrayOf(80, 65, 82, 49)
    private var footer = 0L
    private var pageCount = 0
    private var decodedBytes = 0L
    private var textSize = 0

    fun read(): List<LyricSheet> {
        val size = file.length()
        pqCheck(size >= 12)
        pqCheck(ByteArray(4).also(file::readFully).contentEquals(magic))
        file.seek(size - 8)
        val metadataLength = Integer.reverseBytes(file.readInt())
        pqCheck(ByteArray(4).also(file::readFully).contentEquals(magic))
        pqCheck(metadataLength in 1..MAX_FOOTER && metadataLength.toLong() <= size - 12)
        footer = size - 8 - metadataLength
        file.seek(footer)
        var schema = emptyList<PqSchema>()
        var groups = emptyList<PqGroup>()
        var declaredRows = -1L
        val thrift = PqThrift(PqFileInput(file, size - 8))
        thrift.struct { id, type ->
            when (id) {
                2 -> schema = thrift.objects(type, 4096) { readSchema(thrift) }
                3 -> declaredRows = thrift.number(type)
                4 -> groups = thrift.objects(type, 8192) { readGroup(thrift) }
                else -> thrift.skip(type)
            }
        }
        pqCheck(file.filePointer == size - 8 && declaredRows >= 0 && schema.isNotEmpty())
        val selected = flatLyricColumns(schema)
        if (selected.none { lyricKind(it.name) == 1 }) return emptyList()
        val result = mutableListOf(selected.map(PqSchema::name))
        val wantedTotal = minOf(declaredRows, MAX_ROWS.toLong()).toInt()
        pqCheck(groups.all { it.rows >= 0 })
        var actualRows = 0L
        for (group in groups) {
            pqCheck(group.rows <= declaredRows - actualRows)
            actualRows += group.rows
            val want = minOf(group.rows, (wantedTotal - result.size + 1).toLong()).toInt()
            if (want <= 0) continue
            val chunks = group.columns.filter { it.path.size == 1 }.associateBy { it.path.single() }
            val columns = selected.map { field ->
                val chunk = chunks[field.name] ?: error("Missing Parquet lyric column")
                pqCheck(!chunk.external && chunk.type == field.type && chunk.entries == group.rows)
                readColumn(chunk, field.repetition == 1, want)
            }
            for (row in 0 until want) {
                val cells = columns.map { it[row] }
                val newSize = cells.sumOf(String::length)
                if (newSize > MAX_TEXT - textSize) return sheet(result)
                textSize += newSize
                result.add(cells)
            }
        }
        pqCheck(actualRows == declaredRows)
        return sheet(result)
    }

    private fun sheet(result: List<List<String>>) =
        if (result.size >= 2) listOf(LyricSheet("Parquet", result)) else emptyList()

    private fun flatLyricColumns(schema: List<PqSchema>): List<PqSchema> {
        val result = mutableListOf<PqSchema>()
        val names = mutableSetOf<String>()
        var index = 1
        fun visit(depth: Int) {
            pqCheck(depth <= 32 && index < schema.size)
            val field = schema[index++]
            val kind = lyricKind(field.name)
            if (depth == 1 && field.children == 0 && field.repetition in 0..1 &&
                (field.type == 6 || kind == 3 && field.type in setOf(1, 2, 4, 5)) &&
                kind != 0
            ) {
                pqCheck(result.size < MAX_COLUMNS && names.add(field.name))
                result.add(field)
            }
            repeat(field.children) { visit(depth + 1) }
        }
        val root = schema.first()
        pqCheck(root.type == -1)
        repeat(root.children) { visit(1) }
        pqCheck(index == schema.size)
        return result
    }

    private fun readSchema(t: PqThrift): PqSchema = PqSchema().apply {
        t.struct { id, type ->
            when (id) {
                1 -> this.type = t.integer(type)
                3 -> repetition = t.integer(type)
                4 -> name = t.string(type)
                5 -> children = t.integer(type).also { pqCheck(it in 0..4096) }
                else -> t.skip(type)
            }
        }
    }

    private fun readGroup(t: PqThrift): PqGroup = PqGroup().apply {
        t.struct { id, type ->
            when (id) {
                1 -> columns = t.objects(type, 4096) { readChunk(t) }.filter {
                    it.path.size == 1 && lyricKind(it.path.single()) != 0
                }
                3 -> rows = t.number(type)
                else -> t.skip(type)
            }
        }
    }

    private fun readChunk(t: PqThrift): PqChunk = PqChunk().apply {
        t.struct { id, type ->
            when (id) {
                1 -> external = t.string(type).isNotEmpty()
                3 -> {
                    pqCheck(type == 12)
                    t.struct { inner, kind ->
                        when (inner) {
                            1 -> this.type = t.integer(kind)
                            3 -> path = t.strings(kind)
                            4 -> codec = t.integer(kind)
                            5 -> entries = t.number(kind)
                            7 -> compressedSize = t.number(kind)
                            9 -> dataOffset = t.number(kind)
                            11 -> dictionaryOffset = t.number(kind)
                            else -> t.skip(kind)
                        }
                    }
                }
                else -> t.skip(type)
            }
        }
    }

    private fun readPage(t: PqThrift): PqPage = PqPage().apply {
        t.struct { id, type ->
            when (id) {
                1 -> this.type = t.integer(type)
                2 -> raw = t.integer(type)
                3 -> packed = t.integer(type)
                4 -> crc = t.integer(type)
                5, 7, 8 -> {
                    pqCheck(type == 12)
                    t.struct { inner, kind ->
                        when (id) {
                            5 -> when (inner) {
                                1 -> values = t.integer(kind)
                                2 -> mode = t.integer(kind)
                                3 -> definitionEncoding = t.integer(kind)
                                4 -> repetitionEncoding = t.integer(kind)
                                else -> t.skip(kind)
                            }
                            7 -> when (inner) {
                                1 -> values = t.integer(kind)
                                2 -> mode = t.integer(kind)
                                else -> t.skip(kind)
                            }
                            else -> when (inner) {
                                1 -> values = t.integer(kind)
                                2 -> nulls = t.integer(kind)
                                3 -> rows = t.integer(kind)
                                4 -> mode = t.integer(kind)
                                5 -> definitionBytes = t.integer(kind)
                                6 -> repetitionBytes = t.integer(kind)
                                7 -> { pqCheck(kind == 1 || kind == 2); compressed = kind == 1 }
                                else -> t.skip(kind)
                            }
                        }
                    }
                }
                else -> t.skip(type)
            }
        }
    }

    private fun readColumn(chunk: PqChunk, optional: Boolean, wanted: Int): List<String> {
        val begin = if (chunk.dictionaryOffset >= 0) chunk.dictionaryOffset else chunk.dataOffset
        pqCheck(begin in 4 until footer && chunk.compressedSize in 1..(footer - begin))
        val end = begin + chunk.compressedSize
        pqCheck(chunk.dataOffset in begin until end)
        file.seek(begin)
        val result = ArrayList<String>(wanted)
        var dictionary: List<String>? = null
        var rowsRead = 0L
        while (file.filePointer < end && result.size < wanted) {
            val pageStart = file.filePointer
            pqCheck(++pageCount <= MAX_PAGES)
            val page = readPage(PqThrift(PqFileInput(file, minOf(end, pageStart + MAX_HEADER))))
            pqCheck(page.raw in 0..MAX_PAGE && page.packed in 0..MAX_PAGE && page.packed.toLong() <= end - file.filePointer)
            if (page.type !in setOf(0, 2, 3)) {
                // INDEX_PAGE and future ignorable page types do not contribute rows.
                file.seek(file.filePointer + page.packed)
                continue
            }
            pqCheck(decodedBytes <= MAX_DECODED_BYTES - page.raw)
            decodedBytes += page.raw
            val packed = ByteArray(page.packed).also(file::readFully)
            page.crc?.let { expected -> pqCheck(CRC32().apply { update(packed) }.value.toInt() == expected) }
            if (page.type == 2) {
                pqCheck(pageStart == chunk.dictionaryOffset && dictionary == null && page.mode in setOf(0, 2) &&
                    page.values in 0..100_000)
                val data = PqBytes(unpack(packed, page.raw, chunk.codec))
                dictionary = List(page.values) { readPlain(data, chunk.type) }
                pqCheck(data.remaining == 0)
                continue
            }
            pqCheck(pageStart >= chunk.dataOffset && page.values in 1..MAX_PAGE_VALUES &&
                page.values.toLong() <= chunk.entries - rowsRead)
            rowsRead += page.values
            val data: PqBytes
            val levels: IntArray?
            if (page.type == 3) {
                pqCheck(page.repetitionBytes == 0 && page.definitionBytes in 0..minOf(page.packed, page.raw) &&
                    page.rows == page.values && page.nulls in 0..page.values)
                levels = if (optional) {
                    val definitions = PqBytes(packed, 0, page.definitionBytes)
                    decodeHybrid(definitions, 1, page.values).also {
                        pqCheck(definitions.remaining == 0 && it.count { level -> level == 0 } == page.nulls)
                    }
                } else {
                    pqCheck(page.definitionBytes == 0 && page.nulls == 0)
                    null
                }
                data = PqBytes(unpack(
                    packed.copyOfRange(page.definitionBytes, packed.size),
                    page.raw - page.definitionBytes,
                    if (page.compressed) chunk.codec else 0,
                ))
            } else {
                data = PqBytes(unpack(packed, page.raw, chunk.codec))
                levels = if (optional) {
                    pqCheck(page.definitionEncoding == 3)
                    val definitions = data.section(data.intLe())
                    decodeHybrid(definitions, 1, page.values).also { pqCheck(definitions.remaining == 0) }
                } else null
            }

            val present = levels?.count { it != 0 } ?: page.values
            val keep = minOf(page.values, wanted - result.size)
            val index = if (page.mode in setOf(2, 8)) {
                pqCheck(dictionary != null)
                if (present == 0) {
                    // Some writers still emit an unused dictionary bit-width byte for all-null pages.
                    if (data.remaining != 0) pqCheck(data.remaining == 1 && data.byte() in 0..31)
                    IntArray(0)
                } else decodeHybrid(data, data.byte(), present)
            } else {
                pqCheck(page.mode == 0)
                null
            }
            var current = 0
            for (row in 0 until page.values) {
                val value = when {
                    levels != null && levels[row] == 0 -> ""
                    index != null -> dictionary?.getOrNull(index[current++]) ?: error("Invalid Parquet dictionary index")
                    else -> readPlain(data, chunk.type)
                }
                if (row < keep) result.add(value)
            }
            pqCheck(data.remaining == 0)
        }
        pqCheck(result.size == wanted)
        return result
    }
}

private val pqlLyrics = setOf(
    "lyric", "lyrics", "text", "line", "lyricline", "original", "originaltext", "content", "歌词", "原文", "歌词原文", "文本",
)
private val pqlCompanions = setOf(
    "translation", "translations", "translated", "translatedtext", "trans", "翻译", "译文", "译词", "歌词译文",
    "romanization", "romanisation", "pronunciation", "transliteration", "pinyin", "音译", "罗马音", "拼音",
)
private val pqlCompanionPrefixes = listOf("translation", "translated", "译文", "翻译", "romanization", "音译")
private val pqlTimes = setOf(
    "time", "start", "timestamp", "starttime", "begin", "offset", "at", "开始", "时间", "开始时间", "时间戳",
    "起点", "秒", "毫秒", "end", "endtime", "stoptime", "stop", "until", "结束", "结束时间", "终点",
)
private val pqlTimeSuffixes = listOf("milliseconds", "millisecond", "毫秒", "ms", "seconds", "second", "sec", "秒", "s")

private fun lyricKind(name: String): Int {
    val key = name.trim().lowercase(Locale.ROOT).filterNot { it.isWhitespace() || it in "_.():/-（）" }
    return when {
        key in pqlLyrics -> 1
        key in pqlCompanions || pqlCompanionPrefixes.any(key::startsWith) -> 2
        key in pqlTimes || pqlTimeSuffixes.any { suffix ->
            key.endsWith(suffix) && key.removeSuffix(suffix).let { it.isEmpty() || it in pqlTimes }
        } -> 3
        else -> 0
    }
}

private fun readPlain(bytes: PqBytes, type: Int): String = when (type) {
    1 -> bytes.intLe().toString()
    2 -> bytes.longLe().toString()
    4 -> Float.fromBits(bytes.intLe()).let { if (it.isFinite()) it.toString() else "" }
    5 -> Double.fromBits(bytes.longLe()).let { if (it.isFinite()) it.toString() else "" }
    6 -> bytes.string(bytes.intLe())
    else -> error("Unsupported Parquet physical type")
}

private fun unpack(packed: ByteArray, rawSize: Int, codec: Int): ByteArray {
    pqCheck(rawSize in 0..MAX_PAGE)
    return when (codec) {
        0 -> packed.also { pqCheck(it.size == rawSize) }
        1 -> snappy(packed, rawSize)
        2 -> {
            val result = ByteArray(rawSize)
            GZIPInputStream(ByteArrayInputStream(packed)).use { gz ->
                var p = 0
                while (p < result.size) {
                    val count = gz.read(result, p, result.size - p)
                    pqCheck(count > 0)
                    p += count
                }
                pqCheck(gz.read() == -1)
            }
            result
        }
        else -> error("Unsupported Parquet compression")
    }
}

// Snappy's unframed block encoding; copies may intentionally overlap previous output.
private fun snappy(source: ByteArray, rawSize: Int): ByteArray {
    val input = PqBytes(source)
    pqCheck(input.varUInt() == rawSize.toLong())
    val result = ByteArray(rawSize)
    var pos = 0
    while (input.remaining > 0) {
        val tag = input.byte()
        var len = tag ushr 2
        val type = tag and 3
        if (type == 0) {
            if (len >= 60) {
                val extra = len - 59
                var encoded = 0L
                repeat(extra) { encoded = encoded or (input.byte().toLong() shl (8 * it)) }
                pqCheck(encoded < rawSize)
                len = encoded.toInt()
            }
            len++
            pqCheck(len <= result.size - pos)
            input.copyInto(result, pos, len)
            pos += len
        } else {
            val offset = when (type) {
                1 -> (((tag and 0xe0) shl 3) or input.byte()).also { len = 4 + ((tag ushr 2) and 7) }
                2 -> (input.byte() or (input.byte() shl 8)).also { len++ }
                else -> input.intLe().also { len++ }
            }
            pqCheck(offset in 1..pos && len <= result.size - pos)
            repeat(len) { result[pos] = result[pos - offset]; pos++ }
        }
    }
    pqCheck(pos == result.size)
    return result
}

// Parquet's hybrid stream: RLE runs or LSB-first groups of eight packed values.
private fun decodeHybrid(source: PqBytes, width: Int, count: Int): IntArray {
    pqCheck(width in 0..31 && count in 0..MAX_PAGE_VALUES)
    val result = IntArray(count)
    var pos = 0
    while (pos < count) {
        val header = source.varUInt()
        pqCheck(header in 2..((MAX_PAGE_VALUES.toLong() + 7) * 2 + 1))
        val run = (header ushr 1).toInt()
        if ((header and 1L) == 0L) {
            pqCheck(run <= count - pos)
            var value = 0
            repeat((width + 7) / 8) { value = value or (source.byte() shl (8 * it)) }
            pqCheck(value >= 0 && (value.toLong() ushr width) == 0L)
            result.fill(value, pos, pos + run)
            pos += run
        } else {
            val total = run * 8
            pqCheck(total <= count - pos + 7)
            var buffer = 0L
            var bits = 0
            val mask = (1L shl width) - 1L
            repeat(total) {
                while (bits < width) {
                    buffer = buffer or (source.byte().toLong() shl bits)
                    bits += 8
                }
                if (pos < count) result[pos++] = (buffer and mask).toInt()
                buffer = buffer ushr width
                bits -= width
            }
        }
    }
    return result
}

private interface PqInput {
    fun byte(): Int
    fun skipBytes(count: Int)
    fun bytes(count: Int): ByteArray
    fun varUInt(): Long {
        var n = 0L
        for (i in 0 until 10) {
            val b = byte()
            pqCheck(i != 9 || b <= 1)
            n = n or ((b and 127).toLong() shl (i * 7))
            if ((b and 128) == 0) return n
        }
        error("Invalid Parquet varint")
    }
}

private class PqFileInput(val file: RandomAccessFile, val end: Long) : PqInput {
    private fun ensure(count: Int) = pqCheck(count >= 0 && count.toLong() <= end - file.filePointer)
    override fun byte(): Int { ensure(1); return file.readUnsignedByte() }
    override fun skipBytes(count: Int) { ensure(count); file.seek(file.filePointer + count) }
    override fun bytes(count: Int): ByteArray { ensure(count); return ByteArray(count).also(file::readFully) }
}

private class PqBytes(val data: ByteArray, var pos: Int = 0, val end: Int = data.size) : PqInput {
    val remaining: Int get() = end - pos
    override fun byte(): Int { pqCheck(remaining > 0); return data[pos++].toInt() and 255 }
    override fun skipBytes(count: Int) { pqCheck(count in 0..remaining); pos += count }
    override fun bytes(count: Int): ByteArray {
        val start = pos
        skipBytes(count)
        return data.copyOfRange(start, pos)
    }
    fun section(count: Int): PqBytes {
        val start = pos
        skipBytes(count)
        return PqBytes(data, start, pos)
    }
    fun string(count: Int): String {
        pqCheck(count in 0..MAX_CELL)
        val start = pos
        skipBytes(count)
        return data.decodeToString(start, pos, throwOnInvalidSequence = true)
    }
    fun copyInto(target: ByteArray, targetPos: Int, count: Int) {
        val start = pos
        skipBytes(count)
        data.copyInto(target, targetPos, start, pos)
    }
    fun intLe(): Int = byte() or (byte() shl 8) or (byte() shl 16) or (byte() shl 24)
    fun longLe(): Long = (intLe().toLong() and 0xffff_ffffL) or (intLe().toLong() shl 32)
}

private class PqThrift(private val input: PqInput) {
    private var depth = 0
    private var fields = 0
    fun struct(field: (Int, Int) -> Unit) {
        pqCheck(++depth <= 32)
        var previous = 0
        while (true) {
            val header = input.byte()
            if (header == 0) break
            pqCheck(++fields <= 1_000_000)
            val delta = header ushr 4
            val id = if (delta == 0) integer(4) else previous + delta
            pqCheck(id in 1..32767)
            field(id, header and 15)
            previous = id
        }
        depth--
    }

    fun number(type: Int): Long {
        pqCheck(type in 4..6)
        val z = input.varUInt()
        return (z ushr 1) xor -(z and 1)
    }
    fun integer(type: Int): Int = number(type).also { pqCheck(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE) }.toInt()

    fun string(type: Int): String {
        pqCheck(type == 8)
        return input.bytes(length(4096)).decodeToString(throwOnInvalidSequence = true)
    }
    private fun length(max: Int): Int = input.varUInt().also { pqCheck(it in 0..max.toLong()) }.toInt()

    private fun collection(): Pair<Int, Int> {
        val header = input.byte()
        val n = header ushr 4
        return (header and 15) to if (n == 15) length(1_000_000) else n
    }
    fun <T> objects(type: Int, bound: Int, read: () -> T): List<T> {
        pqCheck(type == 9)
        val (element, n) = collection()
        pqCheck(element == 12 && n <= bound)
        return List(n) { read() }
    }
    fun strings(type: Int): List<String> {
        pqCheck(type == 9)
        val (element, n) = collection()
        pqCheck(element == 8 && n <= 32)
        return List(n) { string(8) }
    }

    fun skip(type: Int, direct: Boolean = true) {
        pqCheck(depth < 32)
        depth++
        when (type) {
            1, 2 -> if (!direct) pqCheck(input.byte() in 1..2)
            3 -> input.skipBytes(1)
            4, 5, 6 -> input.varUInt()
            7 -> input.skipBytes(8)
            8 -> input.skipBytes(length(MAX_FOOTER))
            9, 10 -> {
                val (element, n) = collection()
                repeat(n) { skip(element, direct = false) }
            }
            11 -> {
                val n = length(1_000_000)
                if (n > 0) {
                    val types = input.byte()
                    repeat(n) {
                        skip(types ushr 4, direct = false)
                        skip(types and 15, direct = false)
                    }
                }
            }
            12 -> struct { _, inner -> skip(inner) }
            else -> error("Invalid Parquet Compact Thrift type")
        }
        depth--
    }
}

private fun pqCheck(value: Boolean) { require(value) { "Invalid or unsupported Parquet lyric data" } }
