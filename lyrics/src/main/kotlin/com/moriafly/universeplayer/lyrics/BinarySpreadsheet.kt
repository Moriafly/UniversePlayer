package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.IOException
import java.io.StringReader
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource
import org.xml.sax.SAXException

// Microsoft [MS-XLS] BIFF8 and [MS-XLSB] binary record definitions.
// https://learn.microsoft.com/openspecs/office_file_formats/ms-xls/b6231b92-d32e-4626-badd-c3310a672bab
// https://learn.microsoft.com/openspecs/office_file_formats/ms-xlsb/30e2eaae-0b1e-4e8e-a465-e1ce5575868d
internal fun readBinarySpreadsheet(file: File, extension: String): List<LyricSheet> = try {
    boundedOffice {
        if (file.length() !in 1..16_777_216) return@boundedOffice null
        when (extension.lowercase()) {
            "xls" -> {
                val cfb = ReadOnlyCompoundFile(file.readBytes())
                readBiff8(cfb.stream("Workbook") ?: cfb.stream("Book") ?: return@boundedOffice null)
            }
            "xlsb" -> ZipFile(file).use(::readXlsb)
            else -> null
        }
    }.orEmpty()
} catch (_: IOException) {
    emptyList()
} catch (_: SAXException) {
    emptyList()
} catch (_: javax.xml.parsers.ParserConfigurationException) {
    emptyList()
}

private class GridBudget(var slots: Int = 0, var text: Int = 0, var rows: Int = 0)

private class SheetGrid(private val label: String, private val budget: GridBudget) {
    val rows = ArrayList<MutableList<String>>()
    fun put(row: Int, col: Int, text: String?) {
        if (text == null) return
        if (row !in 0 until 100_000 || col !in 0 until 16_384) throw InvalidOfficeFile()
        while (rows.size <= row) {
            if (++budget.rows > 100_000) throw InvalidOfficeFile()
            rows.add(ArrayList())
        }
        val cells = rows[row]
        while (cells.size <= col) {
            if (++budget.slots > 500_000) throw InvalidOfficeFile()
            cells.add("")
        }
        budget.text += text.length
        if (budget.text > 4_194_304) throw InvalidOfficeFile()
        cells[col] = text
    }
    fun finish() = LyricSheet(label, rows)
}

private data class SheetRecord(val type: Int, val from: Int, val end: Int) {
    val size: Int get() = end - from
}

private fun biffRecord(bytes: ByteArray, at: Int): SheetRecord {
    val type = bytes.u16(at)
    val size = bytes.u16(at + 2)
    return SheetRecord(type, at + 4, bytes.endOf(at + 4, size))
}

private class BiffStringCursor(private val bytes: ByteArray, private val segments: List<SheetRecord>, start: Int = 0) {
    private var block = 0
    private var at = segments.first().from + start
    private fun next() {
        if (block + 1 >= segments.size) throw InvalidOfficeFile()
        at = segments[++block].from
    }
    fun byte(): Int {
        while (at == segments[block].end) next()
        return bytes.u8(at++)
    }
    fun short(): Int = byte() or (byte() shl 8)
    private fun int(): Int = short() or (short() shl 16)
    fun string(chars: Int = short()): String {
        if (chars !in 0..32_767) throw InvalidOfficeFile()
        val flags = byte()
        val richRuns = if (flags and 8 != 0) short() else 0
        val ext = if (flags and 4 != 0) int() else 0
        if (ext !in 0..1_048_576) throw InvalidOfficeFile()
        var utf16 = flags and 1 != 0
        val out = StringBuilder(chars)
        repeat(chars) {
            if (at == segments[block].end) {
                next()
                utf16 = byte() and 1 != 0
            }
            if (utf16 && segments[block].end - at < 2) throw InvalidOfficeFile()
            out.append((if (utf16) short() else byte()).toChar())
        }
        repeat(richRuns * 4 + ext) { byte() }
        return out.toString()
    }
}

private fun biffSegments(bytes: ByteArray, first: SheetRecord): List<SheetRecord> {
    val parts = arrayListOf(first)
    var at = first.end
    while (at < bytes.size - 3 && bytes.u16(at) == 0x003c) {
        if (parts.size >= 2048) throw InvalidOfficeFile()
        val part = biffRecord(bytes, at)
        if (part.size == 0) throw InvalidOfficeFile()
        parts.add(part)
        at = part.end
    }
    return parts
}

private fun readBiff8(bytes: ByteArray): List<LyricSheet> {
    val first = biffRecord(bytes, 0)
    if (first.type != 0x0809 || first.size < 4 || bytes.u16(first.from) != 0x0600 ||
        bytes.u16(first.from + 2) != 5
    ) return emptyList()
    val names = ArrayList<Pair<String, Int>>()
    val cellTypes = setOf(0x00fd, 0x0204, 0x00d6, 0x0203, 0x027e, 0x0205, 0x0006, 0x00bd)
    val strings = ArrayList<String>()
    var totalText = 0
    var at = first.end
    var endGlobals = false
    while (at < bytes.size) {
        val r = biffRecord(bytes, at)
        at = r.end
        when (r.type) {
            0x000a -> { endGlobals = true; break }
            0x002f -> return emptyList() // FILEPASS: never decrypt encrypted workbooks.
            0x0085 -> if (r.size >= 8 && bytes.u8(r.from + 5) == 0) {
                if (names.size >= 64) throw InvalidOfficeFile()
                val name = BiffStringCursor(bytes, listOf(r), 7).string(bytes.u8(r.from + 6))
                if (name.isNotEmpty()) names.add(name to bytes.i32(r.from))
            }
            0x00fc -> {
                if (r.size < 8 || strings.isNotEmpty()) throw InvalidOfficeFile()
                val count = bytes.i32(r.from + 4)
                if (count !in 0..100_000) throw InvalidOfficeFile()
                val segments = biffSegments(bytes, r)
                val cursor = BiffStringCursor(bytes, segments, 8)
                at = segments.last().end
                repeat(count) {
                    val value = cursor.string()
                    totalText += value.length
                    if (totalText > 2_097_152) throw InvalidOfficeFile()
                    strings.add(value)
                }
            }
        }
    }
    if (!endGlobals || names.any { it.second < at }) return emptyList()
    val budget = GridBudget()
    return names.map { (name, start) ->
        val grid = SheetGrid(name, budget)
        val bof = biffRecord(bytes, start)
        if (bof.type != 0x0809 || bof.size < 4 || bytes.u16(bof.from + 2) != 0x0010) throw InvalidOfficeFile()
        var pos = bof.end
        var pending: Pair<Int, Int>? = null
        var finished = false
        while (pos < bytes.size) {
            val r = biffRecord(bytes, pos)
            pos = r.end
            val p = r.from
            if (r.type == 0x000a) { finished = true; break }
            if (r.type == 0x0207 && pending != null) {
                val parts = biffSegments(bytes, r)
                val value = BiffStringCursor(bytes, parts).string()
                grid.put(pending.first, pending.second, value)
                pending = null
                pos = parts.last().end
                continue
            }
            if (r.type !in cellTypes) continue
            if (r.size < 6) throw InvalidOfficeFile()
            val row = bytes.u16(p)
            val col = bytes.u16(p + 2)
            val value = when (r.type) {
                0x00fd -> if (r.size >= 10) strings.getOrNull(bytes.i32(p + 6)) else null
                0x0204, 0x00d6 -> BiffStringCursor(bytes, listOf(r), 6).string()
                0x0203 -> if (r.size >= 14) formatNumber(bytes, p + 6) else null
                0x027e -> if (r.size >= 10) formatRk(bytes.i32(p + 6)) else null
                0x0205 -> if (r.size >= 8 && bytes.u8(p + 7) == 0) boolText(bytes.u8(p + 6)) else null
                0x0006 -> {
                    if (r.size < 14) throw InvalidOfficeFile()
                    pending = null
                    if (bytes.u16(p + 12) != 0xffff) formatNumber(bytes, p + 6)
                    else when (bytes.u8(p + 6)) {
                        0 -> { pending = row to col; null }
                        1 -> boolText(bytes.u8(p + 8))
                        else -> null
                    }
                }
                0x00bd -> {
                    if ((r.size - 6) % 6 != 0) throw InvalidOfficeFile()
                    val length = (r.size - 6) / 6
                    if (col + length - 1 != bytes.u16(r.end - 2)) throw InvalidOfficeFile()
                    repeat(length) { i -> grid.put(row, col + i, formatRk(bytes.i32(p + 6 + 6 * i))) }
                    null
                }
                else -> null
            }
            grid.put(row, col, value)
        }
        if (!finished) throw InvalidOfficeFile()
        grid.finish()
    }
}

private fun boolText(value: Int): String = if (value == 0) "FALSE" else "TRUE"

private fun formatNumber(bytes: ByteArray, p: Int): String? =
    formatNumber(Double.fromBits((bytes.i32(p).toLong() and 0xffffffffL) or (bytes.i32(p + 4).toLong() shl 32)))

private fun formatNumber(value: Double): String? =
    if (!value.isFinite()) null else java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

private fun formatRk(raw: Int): String? {
    val number = if (raw and 2 != 0) (raw shr 2).toDouble()
        else Double.fromBits((raw.toLong() and 0xfffffffcL) shl 32)
    return formatNumber(if (raw and 1 != 0) number / 100 else number)
}

private fun readXlsb(zip: ZipFile): List<LyricSheet> {
    if (zip.size() > 512) return emptyList()
    var total = 0
    fun entry(name: String, bound: Int = 8_388_608): ByteArray? {
        val resource = zip.getEntry(name) ?: return null
        if (resource.isDirectory || resource.size !in 1..bound.toLong()) throw InvalidOfficeFile()
        return zip.getInputStream(resource).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (n > bound - out.size() || total > 24_000_000) throw InvalidOfficeFile()
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    }
    val book = entry("xl/workbook.bin", 2_097_152) ?: return emptyList()
    val relationships = entry("xl/_rels/workbook.bin.rels", 524_288) ?: return emptyList()
    val targets = xlsbSheetRelationships(relationships)
    val strings = ArrayList<String>()
    var totalText = 0
    entry("xl/sharedStrings.bin")?.let { sst ->
        for (r in xlsbRecords(sst)) when (r.type) {
            19 -> {
                if (r.size < 5 || strings.size >= 100_000) throw InvalidOfficeFile()
                val value = xlsbString(sst, r.from + 1, r.end).first // RichStr flags follow no text.
                totalText += value.length
                if (totalText > 2_097_152) throw InvalidOfficeFile()
                strings.add(value)
            }
            160 -> break
        }
    }
    val titles = ArrayList<Pair<String, String>>()
    for (r in xlsbRecords(book)) if (r.type == 156) {
        if (r.size < 16 || titles.size >= 64) throw InvalidOfficeFile()
        // Pre-release Excel used an extra 4-byte prefix before the tab ID. Only switch
        // when the published layout has an invalid tab ID, then validate the whole record.
        val offset = if (book.i32(r.from + 4) in 1..65535) r.from + 8
            else if (r.size >= 20 && book.i32(r.from + 8) in 1..65535) r.from + 12
            else throw InvalidOfficeFile()
        val (rid, next) = if (book.i32(offset) == -1) "" to offset + 4 else xlsbString(book, offset, r.end)
        val (name, afterName) = xlsbString(book, next, r.end)
        if (afterName != r.end || name.isBlank() || name.length > 31) throw InvalidOfficeFile()
        val target = targets[rid] ?: continue // Chartsheets and macrosheets are intentionally not imported.
        titles.add(name to target)
    }
    val budget = GridBudget()
    return titles.map { (name, target) ->
        val bytes = entry(target) ?: throw InvalidOfficeFile()
        val grid = SheetGrid(name, budget)
        var inData = false
        var ended = false
        var row = -1
        for (r in xlsbRecords(bytes)) {
            if (r.type == 145) { inData = true; continue }
            if (r.type == 146) { ended = true; break }
            if (!inData) continue
            if (r.type == 0) {
                if (r.size < 4) throw InvalidOfficeFile()
                row = bytes.i32(r.from)
                continue
            }
            val p = r.from
            val required = when (r.type) {
                2, 6, 7, 8 -> 12
                4, 10 -> 9
                5, 9 -> 16
                62 -> 13
                else -> continue
            }
            if (row < 0 || r.size < required) throw InvalidOfficeFile()
            val col = bytes.i32(p)
            val value = when (r.type) {
                2 -> formatRk(bytes.i32(p + 8))
                4, 10 -> boolText(bytes.u8(p + 8))
                5, 9 -> formatNumber(bytes, p + 8)
                6, 8 -> xlsbString(bytes, p + 8, r.end).first
                7 -> strings.getOrNull(bytes.i32(p + 8))
                62 -> xlsbString(bytes, p + 9, r.end).first
                else -> null
            }
            grid.put(row, col, value)
        }
        if (!inData || !ended) throw InvalidOfficeFile()
        grid.finish()
    }
}

private fun xlsbString(data: ByteArray, start: Int, end: Int): Pair<String, Int> {
    if (start > end - 4) throw InvalidOfficeFile()
    val chars = data.i32(start)
    if (chars !in 0..32767 || chars * 2 > end - start - 4) throw InvalidOfficeFile()
    return String(data, start + 4, chars * 2, Charsets.UTF_16LE) to start + 4 + chars * 2
}

private fun xlsbRecords(data: ByteArray): Sequence<SheetRecord> = sequence {
    var p = 0
    fun variable(max: Int): Int {
        var value = 0
        repeat(max) { i ->
            val byte = data.u8(p++)
            value = value or ((byte and 127) shl (7 * i))
            if (byte < 128) return value
        }
        throw InvalidOfficeFile()
    }
    while (p < data.size) {
        val type = variable(2)
        val size = variable(4)
        val r = SheetRecord(type, p, data.endOf(p, size))
        yield(r)
        p = r.end
    }
}

private val sheetTarget = Regex("worksheets/[A-Za-z0-9._-]+\\.bin")
private fun xlsbSheetRelationships(bytes: ByteArray): Map<String, String> {
    val input = String(bytes, Charsets.UTF_8)
    if ("<!DOCTYPE" in input || "<!ENTITY" in input || '\u0000' in input) throw InvalidOfficeFile()
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setExpandEntityReferences(false)
    }
    val builder = factory.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw SAXException("External relationship XML is not allowed") }
    val root = builder.parse(InputSource(StringReader(input))).documentElement ?: throw InvalidOfficeFile()
    val ns = "http://schemas.openxmlformats.org/package/2006/relationships"
    if (root.namespaceURI != ns || root.localName != "Relationships") throw InvalidOfficeFile()
    val out = HashMap<String, String>()
    val relations = root.getElementsByTagNameNS(ns, "Relationship")
    if (relations.length > 512) throw InvalidOfficeFile()
    for (i in 0 until relations.length) {
        val entry = relations.item(i) as org.w3c.dom.Element
        if (entry.parentNode != root || entry.getAttribute("TargetMode").equals("External", true)) continue
        val type = entry.getAttribute("Type")
        if (type != "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" &&
            type != "http://purl.oclc.org/ooxml/officeDocument/relationships/worksheet"
        ) continue
        val target = entry.getAttribute("Target").removePrefix("/xl/")
        if (sheetTarget.matches(target)) out[entry.getAttribute("Id")] = "xl/" + target
    }
    return out
}
