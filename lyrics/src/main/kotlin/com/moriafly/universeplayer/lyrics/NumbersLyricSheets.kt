package com.moriafly.universeplayer.lyrics

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.roundToLong

// Modern Apple Numbers object graph, tile storage, and BNC v5 cell encoding:
// https://github.com/den-frie-vilje/cupertino-files/blob/main/research/numbers-cells.md
// https://github.com/masaccio/numbers-parser/blob/main/docs/Numbers.md
// Older cell buffers: https://oss.sheetjs.com/notes/iwa/
internal fun readNumbersLyricSheets(file: File): List<LyricSheet> = try {
    if (file.length() !in 1..16_777_216) emptyList()
    else ZipFile(file).use { zip -> readNumbersSheets(readNumbersObjects(zip)) }
} catch (_: IOException) {
    emptyList()
} catch (_: IllegalArgumentException) {
    emptyList()
}

private fun badNumbers(): Nothing = throw IllegalArgumentException("Malformed or unsupported Numbers workbook")

private data class NumbersObject(val type: Int, val body: IwaCursor) {
    fun fields() = numbersFields(body)
}

private data class NumbersFields(
    val values: Map<Int, List<Long>>,
    val contents: Map<Int, List<IwaCursor>>,
) {
    fun number(n: Int) = values[n]?.firstOrNull()
    fun content(n: Int) = contents[n]?.firstOrNull()?.fork()
    fun children(n: Int) = contents[n].orEmpty().map(::numbersFields)
    fun text(n: Int) = content(n)?.let { it.utf8(it.left) }
    fun reference(n: Int) = content(n)?.let { numbersFields(it).number(1) }
    fun references(n: Int) = children(n).mapNotNull { it.number(1) }
}

private fun numbersFields(segment: IwaCursor): NumbersFields {
    val input = segment.fork()
    val values = HashMap<Int, MutableList<Long>>()
    val nested = HashMap<Int, MutableList<IwaCursor>>()
    var count = 0
    input.fields { field, wire ->
        if (++count > 100_000) badNumbers()
        when (wire) {
            0 -> values.getOrPut(field, ::ArrayList).add(input.varint())
            2 -> nested.getOrPut(field, ::ArrayList).add(input.segment(input.length()))
            else -> input.skip(wire)
        }
    }
    return NumbersFields(values, nested)
}

private fun readNumbersObjects(zip: ZipFile): Map<Long, NumbersObject> {
    val index = zip.entries().asSequence().filter {
        !it.isDirectory && it.name.startsWith("Index/") && it.name.endsWith(".iwa")
    }.take(1025).toList()
    if (index.size > 1024 || index.none { it.name == "Index/Document.iwa" }) badNumbers()
    val objects = HashMap<Long, NumbersObject>()
    var packed = 0
    var decoded = 0
    var records = 0
    val types = setOf(1, 2, 2001, 6000, 6001, 6002, 6005, 6201, 6218)
    for (entry in index) {
        val remaining = 16_777_216 - packed
        if (entry.size <= 0 || entry.size > remaining || entry.size > 4_194_304) badNumbers()
        val raw = ByteArray(entry.size.toInt())
        DataInputStream(zip.getInputStream(entry)).use { input ->
            input.readFully(raw)
            if (input.read() != -1) badNumbers()
        }
        packed += raw.size
        val decodedEntry = iwaUnframe(raw, maxDecoded = 16_777_216 - decoded)
        decoded += decodedEntry.size
        val stream = IwaCursor(decodedEntry)
        while (stream.left > 0) {
            if (++records > 100_000) badNumbers()
            val header = numbersFields(stream.segment(stream.length()))
            val id = header.number(1) ?: badNumbers()
            for (part in header.children(2)) {
                val type = part.number(1)?.toInt() ?: badNumbers()
                val length = part.number(3)?.takeIf { it in 0..stream.left.toLong() }?.toInt() ?: badNumbers()
                val body = stream.segment(length)
                if (type in types && length != 0) objects.putIfAbsent(id, NumbersObject(type, body))
            }
        }
    }
    return objects
}

private fun readNumbersSheets(objects: Map<Long, NumbersObject>): List<LyricSheet> {
    val document = objects[1]?.takeIf { it.type == 1 }?.fields() ?: return emptyList()
    var slots = 0
    var rowCount = 0
    return document.references(1).mapNotNull { id ->
        val sheet = objects[id]?.takeIf { it.type == 2 }?.fields() ?: return@mapNotNull null
        val sheetRows = mutableListOf<List<String>>()
        for (drawable in sheet.references(2)) {
            val info = objects[drawable]?.takeIf { it.type == 6000 }?.fields() ?: continue
            val model = info.reference(2)?.let(objects::get)?.takeIf { it.type == 6001 }?.fields() ?: badNumbers()
            val rows = model.number(6)?.takeIf { it in 0..20_000 }?.toInt() ?: badNumbers()
            val cols = model.number(7)?.takeIf { it in 0..256 }?.toInt() ?: badNumbers()
            val store = model.content(4)?.let(::numbersFields) ?: badNumbers()
            val storage = store.content(3)?.let(::numbersFields) ?: badNumbers()
            val tileRows = (storage.number(2) ?: 256L).takeIf { it in 1..1024 } ?: badNumbers()
            val strings = store.reference(4)?.let(objects::get)?.fields()?.children(3)
                ?.mapNotNull { entry -> entry.number(1)?.let { key -> entry.text(3)?.let { key to it } } }?.toMap().orEmpty()
            val rich = store.reference(17)?.let(objects::get)?.fields()?.children(3)?.mapNotNull { entry ->
                val key = entry.number(1) ?: return@mapNotNull null
                val payload = entry.reference(9)?.let(objects::get)?.takeIf { it.type == 6218 }?.fields() ?: return@mapNotNull null
                val text = payload.reference(1)?.let(objects::get)?.takeIf { it.type == 2001 }?.fields()?.let { textStorage ->
                    textStorage.contents[3]?.joinToString("") { content -> content.fork().let { it.utf8(it.left) } }
                }
                text?.let { key to it }
            }?.toMap().orEmpty()
            val grid = sortedMapOf<Int, List<String>>()
            val tileStarts = store.content(9)?.let(::numbersFields)?.children(1)?.mapNotNull { node ->
                node.number(2)?.let { index -> node.number(1)?.let { row -> index to row } }
            }?.toMap().orEmpty()
            for ((tileIndex, tileRef) in storage.children(1).withIndex()) {
                val tileId = tileRef.number(1)?.takeIf { it in 0..20_000 } ?: badNumbers()
                val tile = tileRef.reference(2)?.let(objects::get)?.takeIf { it.type == 6002 }?.fields() ?: badNumbers()
                val start = tileStarts[tileIndex.toLong()] ?: tileId * tileRows
                // Prefer the modern row buffer if both encodings are present.
                for (row in tile.children(5)) {
                    val local = row.number(1)?.takeIf { it in 0 until tileRows } ?: badNumbers()
                    val position = (start + local).takeIf { it in 0 until rows.toLong() }?.toInt() ?: badNumbers()
                    val modern = row.content(6)
                    val data = modern ?: row.content(3) ?: continue
                    val offsets = row.content(if (modern != null) 7 else 4) ?: badNumbers()
                    val line = readCellRow(data, offsets, modern != null && row.number(8) == 1L, cols, strings, rich)
                    if (line.isNotEmpty()) {
                        slots += line.size
                        if (slots > 250_000 || grid.put(position, line) != null) badNumbers()
                    }
                }
            }
            if (grid.isNotEmpty()) {
                if (sheetRows.isNotEmpty()) sheetRows.add(emptyList()) // boundary between independent tables
                val height = grid.lastKey() + 1
                rowCount += height
                if (rowCount > 20_000) badNumbers()
                repeat(height) { row -> sheetRows.add(grid[row].orEmpty()) }
            }
        }
        sheetRows.takeIf { it.isNotEmpty() }?.let { LyricSheet(sheet.text(1).orEmpty(), it) }
    }
}

private fun readCellRow(
    data: IwaCursor, index: IwaCursor, wide: Boolean, cols: Int,
    strings: Map<Long, String>, rich: Map<Long, String>,
): List<String> {
    if (index.left % 2 != 0 || index.left > 2048) badNumbers()
    val length = data.left
    val factor = if (wide) 4 else 1
    val cells = ArrayList<Pair<Int, Int>>()
    var column = 0
    while (index.left > 0) {
        val value = index.little(2).toInt()
        if (value != 0xffff && column < cols) {
            val offset = value * factor
            if (offset >= length || offset <= (cells.lastOrNull()?.second ?: -1)) badNumbers()
            cells.add(column to offset)
        }
        column++
    }
    val result = mutableListOf<String>()
    var consumed = 0
    for ((i, cell) in cells.withIndex()) {
        val (col, from) = cell
        val to = cells.getOrNull(i + 1)?.second ?: length
        data.take(from - consumed)
        val decoded = decodeNumbersCell(data.segment(to - from), strings, rich)
        consumed = to
        if (!decoded.isNullOrBlank()) {
            while (result.size <= col) result.add("")
            result[col] = decoded
        }
    }
    return result
}

private fun decodeNumbersCell(cell: IwaCursor, strings: Map<Long, String>, rich: Map<Long, String>): String? {
    if (cell.left == 0) return null
    val version = cell.byte()
    if (version in 0..4) return decodeOldNumbersCell(cell, version, strings, rich)
    if (version != 5 || cell.left < 11) return null
    val type = cell.byte()
    cell.take(6)
    val flags = cell.little(4).toInt()
    val decimal = if (flags and 1 != 0) cell.segment(16) else null
    val double = if (flags and 2 != 0) Double.fromBits(cell.little(8)) else null
    if (flags and 4 != 0) cell.take(8) // calendar dates aren't media timestamps
    val string = if (flags and 8 != 0) cell.little(4) else null
    val richText = if (flags and 16 != 0) cell.little(4) else null
    return when (type) {
        2, 10 -> decimal?.let(::readNumbersDecimal)
        3 -> strings[string]
        6 -> double?.let { if (it > 0) "TRUE" else "FALSE" }
        7 -> double?.let(::formatNumbersDuration)
        9 -> rich[richText]
        else -> null
    }
}

private fun decodeOldNumbersCell(
    cell: IwaCursor, version: Int, strings: Map<Long, String>, rich: Map<Long, String>,
): String? {
    if (cell.left < (if (version < 2) 7 else 11)) return null
    if (version < 4) cell.take(1)
    val type = cell.byte()
    cell.take(if (version < 4) 1 else 2)
    val flags = cell.little(if (version < 2) 2 else 4).toInt()
    cell.take(if (version < 2) 2 else 4)
    val prefix = if (version < 2) 0x000002 or 0x000080 or 0x000004 or 0x000008 or 0x000100
        else 0x000002 or 0x000080 or 0x000400 or 0x000800 or 0x000004 or 0x000008 or 0x000100
    cell.take(Integer.bitCount(flags and prefix) * 4)
    val richId = if (flags and 0x0200 != 0) cell.little(4) else null
    if (flags and 0x1000 != 0) cell.take(4)
    if (version >= 2 && flags and 0x2000 != 0) cell.take(4)
    val stringId = if (flags and 0x0010 != 0) cell.little(4) else null
    val number = if (flags and 0x0020 != 0) Double.fromBits(cell.little(8)) else null
    return when (type) {
        2 -> number?.takeIf(Double::isFinite)?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }
        3 -> strings[stringId]
        6 -> number?.let { if (it > 0) "TRUE" else "FALSE" }
        7 -> number?.let(::formatNumbersDuration)
        9 -> rich[richId]
        else -> null
    }
}

private fun readNumbersDecimal(value: IwaCursor): String? {
    val raw = ByteArray(16) { value.byte().toByte() }
    val last = raw[15].toInt() and 255
    val high = raw[14].toInt() and 255
    val exponent = ((last and 127) shl 7 or (high ushr 1)) - 0x1820
    if (exponent !in -100..100) return null
    raw[14] = (high and 1).toByte()
    val mantissa = BigInteger(if (last and 128 != 0) -1 else 1, raw.copyOf(15).reversedArray())
    return BigDecimal(mantissa, -exponent).stripTrailingZeros().toPlainString()
}

private fun formatNumbersDuration(seconds: Double): String? {
    if (!seconds.isFinite() || seconds !in 0.0..359_999.999) return null
    val millis = (seconds * 1000).roundToLong()
    return String.format(Locale.ROOT, "%d:%02d.%03d", millis / 60_000, millis / 1000 % 60, millis % 1000)
}
