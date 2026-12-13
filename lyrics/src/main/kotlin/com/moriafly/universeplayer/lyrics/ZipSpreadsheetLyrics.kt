package com.moriafly.universeplayer.lyrics

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.time.Duration
import java.util.zip.ZipFile

private const val BOOK_MAX_SHEETS = 32
private const val BOOK_MAX_ROWS = 12_000
private const val BOOK_MAX_COLUMNS = 256
private const val BOOK_MAX_CELLS = 150_000
private const val BOOK_MAX_TEXT = 2_097_152
private const val BOOK_MAX_XML = 16 * 1024 * 1024
private const val BOOK_MAX_TOTAL_XML = 48 * 1024 * 1024
private val sheetMainNs = setOf(
    "http://schemas.openxmlformats.org/spreadsheetml/2006/main",
    "http://purl.oclc.org/ooxml/spreadsheetml/main",
)
private val sheetIdNs = setOf(
    "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
    "http://purl.oclc.org/ooxml/officeDocument/relationships",
)
private const val relNs = "http://schemas.openxmlformats.org/package/2006/relationships"
private const val bookOffice = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"
private const val bookTable = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
private const val bookText = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"

private fun invalidBook(): Nothing = throw IllegalArgumentException("Malformed or oversized spreadsheet")

/** Imports only worksheet values and ODF cells. No formulas, links or workbook macros are executed. */
internal fun readZipSpreadsheet(file: File, extension: String): List<LyricSheet> {
    if (file.length() !in 1..128L * 1024 * 1024) return emptyList()
    return try {
        ZipFile(file).use { zip ->
            if (zip.size() > 8192) invalidBook()
            val book = BookZip(zip)
            when (extension.lowercase()) {
                "xlsx", "xlsm" -> readExcelBook(book)
                "ods" -> readOdfBook(book)
                else -> emptyList()
            }
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: XmlPullParserException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}

private class BookZip(private val zip: ZipFile) {
    private var xmlBytes = 0
    fun xml(name: String, action: (XmlPullParser, Int) -> Unit): Boolean {
        val entry = zip.getEntry(name) ?: return false
        if (entry.isDirectory || entry.size > BOOK_MAX_XML) invalidBook()
        val raw = zip.getInputStream(entry)
        val measured = object : FilterInputStream(raw) {
            private var bytes = 0
            private fun consume(n: Int): Int {
                if (n > 0) {
                    bytes += n
                    xmlBytes += n
                    if (bytes > BOOK_MAX_XML || xmlBytes > BOOK_MAX_TOTAL_XML) invalidBook()
                }
                return n
            }
            override fun read(): Int = super.read().also { if (it >= 0) consume(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = consume(super.read(b, off, len))
        }
        measured.use { source ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            }
            parser.setInput(source, null)
            var events = 0
            while (true) {
                val event = parser.nextToken()
                if (event == XmlPullParser.END_DOCUMENT) break
                if (++events > 1_000_000 || parser.depth > 96 || event == XmlPullParser.DOCDECL) invalidBook()
                if (event == XmlPullParser.ENTITY_REF) {
                    val name = parser.name.orEmpty()
                    if (name !in setOf("lt", "gt", "quot", "apos", "amp") && !name.startsWith('#')) invalidBook()
                }
                action(parser, event)
            }
        }
        return true
    }
}

private fun isText(event: Int) =
    event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT || event == XmlPullParser.ENTITY_REF

private class BookBudget {
    private var rows = 0
    private var cells = 0
    private var text = 0
    fun allocate(row: List<String>) {
        if (++rows > BOOK_MAX_ROWS || row.size > BOOK_MAX_CELLS - cells) invalidBook()
        cells += row.size
        for (value in row) {
            if (value.length > BOOK_MAX_TEXT - text) invalidBook()
            text += value.length
        }
    }
}

// OPC relationships refer only to parts inside the selected package. Skip URI schemes, query,
// fragment, encoded backslashes and traversal. No URI is opened, even a valid local target.
private fun bookTarget(owner: String, raw: String): String? {
    val uri = try { URI(raw) } catch (_: java.net.URISyntaxException) { return null }
    if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val path = uri.path ?: return null
    if (path.length !in 1..1024 || '\\' in path || '\u0000' in path || path.startsWith("//")) return null
    val segments = mutableListOf<String>()
    if (!path.startsWith('/')) segments.addAll(owner.substringBeforeLast('/', "").split('/').filter(String::isNotEmpty))
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (segments.isEmpty()) return null else segments.removeAt(segments.lastIndex)
            else -> segments += segment
        }
    }
    return segments.joinToString("/").takeIf(String::isNotEmpty)
}

private data class BookRelationship(val kind: String, val part: String)

private fun readRelationships(book: BookZip, file: String, owner: String): Map<String, BookRelationship> = buildMap {
    book.xml(file) { p, t ->
        if (t != XmlPullParser.START_TAG || p.depth != 2 || p.namespace != relNs || p.name != "Relationship") return@xml
        if (size >= 4096) invalidBook()
        val id = p.getAttributeValue(null, "Id") ?: return@xml
        val type = p.getAttributeValue(null, "Type") ?: return@xml
        val mode = p.getAttributeValue(null, "TargetMode")
        val raw = p.getAttributeValue(null, "Target") ?: return@xml
        if (mode != null && !mode.equals("Internal", true)) return@xml
        if (sheetIdNs.none { type.startsWith("$it/") }) return@xml
        val target = bookTarget(owner, raw) ?: return@xml
        if (put(id, BookRelationship(type.substringAfterLast('/'), target)) != null) invalidBook()
    }
}

private fun readExcelBook(book: BookZip): List<LyricSheet> {
    val root = readRelationships(book, "_rels/.rels", "")
    val workbook = root.values.firstOrNull { it.kind == "officeDocument" }?.part ?: "xl/workbook.xml"
    val parent = workbook.substringBeforeLast('/', "")
    val basename = workbook.substringAfterLast('/')
    val relationships = readRelationships(book, (if (parent.isEmpty()) "" else "$parent/") + "_rels/$basename.rels", workbook)
    val sheets = mutableListOf<Pair<String, String>>()
    var container = -1
    book.xml(workbook) { p, t ->
        if (t == XmlPullParser.START_TAG && p.namespace in sheetMainNs) {
            if (p.name == "sheets" && p.depth == 2) container = p.depth
            if (p.name == "sheet" && p.depth == container + 1 && container > 0) {
                val id = sheetIdNs.firstNotNullOfOrNull { p.getAttributeValue(it, "id") }
                val relation = relationships[id]?.takeIf { it.kind == "worksheet" }
                val name = p.getAttributeValue(null, "name")
                if (relation != null && !name.isNullOrBlank()) {
                    if (sheets.size >= BOOK_MAX_SHEETS || name.length > 256) invalidBook()
                    sheets += name to relation.part
                }
            }
        } else if (t == XmlPullParser.END_TAG && p.depth == container) container = -1
    }
    if (sheets.isEmpty()) return emptyList()
    val sst = relationships.values.firstOrNull { it.kind == "sharedStrings" }?.part
    val styles = relationships.values.firstOrNull { it.kind == "styles" }?.part
    val shared = if (sst == null) emptyList() else readExcelStrings(book, sst)
    val format = if (styles == null) emptyList() else readExcelTimeStyles(book, styles)
    val budget = BookBudget()
    return sheets.mapNotNull { (name, part) ->
        val rows = readExcelSheet(book, part, shared, format, budget)
        rows.takeIf { it.isNotEmpty() }?.let { LyricSheet(name, it) }
    }
}

private fun readExcelStrings(book: BookZip, part: String): List<String> {
    val strings = mutableListOf<String>()
    val value = StringBuilder()
    var textTotal = 0
    var item = -1
    var capture = -1
    var phonetic = -1
    book.xml(part) { p, t ->
        when {
            t == XmlPullParser.START_TAG && p.namespace in sheetMainNs -> when {
                p.name == "si" && p.depth == 2 -> { item = p.depth; value.clear() }
                item > 0 && p.name == "rPh" -> phonetic = p.depth
                item > 0 && phonetic < 0 && p.name == "t" -> capture = p.depth
            }
            t == XmlPullParser.END_TAG -> when (p.depth) {
                capture -> capture = -1
                phonetic -> phonetic = -1
                item -> {
                    if (strings.size >= BOOK_MAX_CELLS) invalidBook()
                    strings += value.toString()
                    item = -1
                }
            }
            capture > 0 && isText(t) -> {
                val s = p.text.orEmpty()
                if (s.length > BOOK_MAX_TEXT - textTotal) invalidBook()
                textTotal += s.length
                value.append(s)
            }
        }
    }
    return strings
}

private fun readExcelTimeStyles(book: BookZip, part: String): List<Boolean> {
    val custom = mutableMapOf<Int, String>()
    val styles = mutableListOf<Int>()
    var xf = -1
    book.xml(part) { p, t ->
        if (t == XmlPullParser.START_TAG && p.namespace in sheetMainNs) {
            when {
                p.name == "numFmt" && p.depth == 3 -> {
                    val id = p.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                    val code = p.getAttributeValue(null, "formatCode")
                    if (id != null && code != null && code.length <= 1024) custom[id] = code
                }
                p.name == "cellXfs" && p.depth == 2 -> xf = p.depth
                p.name == "xf" && xf > 0 && p.depth == xf + 1 -> {
                    if (styles.size >= 100_000) invalidBook()
                    styles += p.getAttributeValue(null, "numFmtId")?.toIntOrNull() ?: 0
                }
            }
        } else if (t == XmlPullParser.END_TAG && p.depth == xf) xf = -1
    }
    return styles.map { id ->
        if (id in setOf(18, 19, 20, 21, 45, 46, 47)) true
        else custom[id]?.let { raw ->
            val clean = raw.lowercase().replace(Regex("\"[^\"]*\"|\\\\.|_.|\\*."), "")
                .replace(Regex("""\[(?![hms]+])[\w+\-.$, ]*]"""), "")
            ('h' in clean || 's' in clean) && 'y' !in clean && 'd' !in clean
        } == true
    }
}

private fun formatBookTime(millis: Long): String {
    if (millis < 0) return ""
    val h = millis / 3_600_000
    val m = (millis / 60_000 % 60).toString().padStart(2, '0')
    val s = (millis / 1_000 % 60).toString().padStart(2, '0')
    val ms = (millis % 1_000).toString().padStart(3, '0')
    return "$h:$m:$s.$ms"
}

private fun excelTime(text: String): String? = try {
    if (text.length > 40) null else {
        val days = text.toBigDecimalOrNull()
        if (days == null || days.scale() !in -100..100 || days.signum() < 0 || days > BigDecimal("1000")) null
        else formatBookTime((days * BigDecimal("86400000")).setScale(0, RoundingMode.HALF_UP).longValueExact())
    }
} catch (_: ArithmeticException) { null }

private fun excelColumn(ref: String?): Int? {
    if (ref == null) return null
    val prefix = ref.takeWhile { it in 'A'..'Z' || it in 'a'..'z' }
    if (prefix.length !in 1..3 || ref.length == prefix.length || !ref.drop(prefix.length).all { it in '0'..'9' }) return null
    return prefix.fold(0) { value, ch -> value * 26 + (ch.uppercaseChar() - 'A') + 1 } - 1
}

private fun readExcelSheet(
    book: BookZip, part: String, shared: List<String>, timeStyles: List<Boolean>, budget: BookBudget,
): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    val row = mutableListOf<String>()
    var column = 0
    var data = -1
    var rowDepth = -1
    var rowNumber = 0
    var lastStoredRow = 0
    var cell = -1
    var phonetic = -1
    var inline = -1
    var formula = false
    var capture = -1
    var type = ""
    var style = -1
    val value = StringBuilder()
    book.xml(part) { p, t ->
        when {
            t == XmlPullParser.START_TAG && p.namespace in sheetMainNs -> when {
                p.name == "sheetData" && p.depth == 2 -> data = p.depth
                data > 0 && p.name == "row" && p.depth == data + 1 -> {
                    rowDepth = p.depth; column = 0; row.clear()
                    val explicitNumber = p.getAttributeValue(null, "r")?.toIntOrNull()
                    val next = explicitNumber ?: (rowNumber + 1)
                    if (next <= rowNumber || next > 1_048_576) invalidBook()
                    rowNumber = next
                }
                rowDepth > 0 && p.name == "c" && p.depth == rowDepth + 1 -> {
                    val ref = p.getAttributeValue(null, "r")
                    column = if (ref == null) column else excelColumn(ref) ?: invalidBook()
                    type = p.getAttributeValue(null, "t").orEmpty()
                    style = p.getAttributeValue(null, "s")?.toIntOrNull() ?: -1
                    cell = p.depth; value.clear(); formula = false
                }
                cell > 0 && p.name == "f" && p.depth == cell + 1 -> formula = true
                cell > 0 && p.name == "v" && p.depth == cell + 1 -> capture = p.depth
                cell > 0 && p.name == "is" && p.depth == cell + 1 && type == "inlineStr" -> inline = p.depth
                inline > 0 && p.name == "rPh" -> phonetic = p.depth
                inline > 0 && phonetic < 0 && p.name == "t" -> capture = p.depth
            }
            t == XmlPullParser.END_TAG -> when (p.depth) {
                capture -> capture = -1
                phonetic -> phonetic = -1
                inline -> inline = -1
                cell -> {
                    val raw = value.toString()
                    val entry = when (type) {
                        "s" -> shared.getOrNull(raw.trim().toIntOrNull() ?: -1).orEmpty()
                        "e" -> ""
                        "b" -> if (raw == "1") "TRUE" else if (raw == "0") "FALSE" else ""
                        "d", "str" -> raw
                        "inlineStr" -> if (formula) "" else raw
                        "", "n" -> if (timeStyles.getOrNull(style) == true) excelTime(raw).orEmpty() else raw
                        else -> ""
                    }
                    if (column in 0 until BOOK_MAX_COLUMNS) {
                        if (entry.isNotEmpty()) {
                            while (row.size <= column) row += ""
                            row[column] = entry
                        }
                    } else if (entry.isNotEmpty()) invalidBook()
                    column++
                    cell = -1
                }
                rowDepth -> {
                    if (row.isNotEmpty()) {
                        if (lastStoredRow > 0) {
                            val gap = rowNumber - lastStoredRow - 1
                            if (gap > BOOK_MAX_ROWS) invalidBook()
                            repeat(gap) {
                                val blank = emptyList<String>()
                                budget.allocate(blank)
                                rows.add(blank)
                            }
                        }
                        budget.allocate(row)
                        rows += row.toList()
                        lastStoredRow = rowNumber
                    }
                    rowDepth = -1
                }
                data -> data = -1
            }
            capture > 0 && isText(t) -> {
                val chunk = p.text.orEmpty()
                if (chunk.length > BOOK_MAX_TEXT - value.length) invalidBook()
                value.append(chunk)
            }
        }
    }
    return rows
}

private fun readOdfBook(book: BookZip): List<LyricSheet> {
    val sheets = mutableListOf<LyricSheet>()
    val rows = mutableListOf<List<String>>()
    val row = mutableListOf<String>()
    val value = StringBuilder()
    val budget = BookBudget()
    var sheetName = ""
    var body = -1
    var table = -1
    var rowAt = -1
    var cell = -1
    var prose = -1
    var ignored = -1
    var repeated = 1
    var repeatRows = 1
    var pendingBlankRows = 0L
    var column = 0
    var source: String? = null
    var seenParagraph = false
    fun repeats(p: XmlPullParser, name: String): Int {
        val raw = p.getAttributeValue(bookTable, name) ?: return 1
        return raw.toIntOrNull()?.takeIf { it > 0 } ?: invalidBook()
    }
    fun append(s: String) {
        if (s.length > BOOK_MAX_TEXT - value.length) invalidBook()
        value.append(s)
    }
    book.xml("content.xml") { p, t ->
        val ns = p.namespace
        val name = p.name
        val depth = p.depth
        when {
            t == XmlPullParser.START_TAG && ignored < 0 -> when {
                ns == bookOffice && name == "spreadsheet" && depth == 3 -> body = depth
                body > 0 && ns == bookTable && name == "table" && depth == body + 1 -> {
                    if (sheets.size >= BOOK_MAX_SHEETS) invalidBook()
                    table = depth; rows.clear(); pendingBlankRows = 0L
                    sheetName = p.getAttributeValue(bookTable, "name").orEmpty().take(256)
                }
                table > 0 && ns == bookTable && name == "table-row" && rowAt < 0 -> {
                    rowAt = depth; row.clear(); column = 0
                    repeatRows = repeats(p, "number-rows-repeated")
                }
                rowAt > 0 && cell < 0 && depth == rowAt + 1 && ns == bookTable && name in setOf("table-cell", "covered-table-cell") -> {
                    cell = depth; value.clear(); seenParagraph = false
                    repeated = repeats(p, "number-columns-repeated")
                    source = when {
                        name == "covered-table-cell" -> null
                        else -> when (p.getAttributeValue(bookOffice, "value-type")) {
                            "time" -> p.getAttributeValue(bookOffice, "time-value")?.let(::odfTime)
                            "float", "currency", "percentage" -> p.getAttributeValue(bookOffice, "value")
                            "boolean" -> p.getAttributeValue(bookOffice, "boolean-value")
                            "date" -> p.getAttributeValue(bookOffice, "date-value")
                            "string" -> p.getAttributeValue(bookOffice, "string-value")
                            else -> null
                        }
                    }
                    // Use real text paragraphs when available for string cells; numeric/date/time
                    // typed values use machine-readable cached values, not localized display.
                }
                cell > 0 && ((ns == bookOffice && name == "annotation") || (ns == bookText && name in setOf("note", "ruby-text"))) -> ignored = depth
                cell > 0 && ns == bookText && name in setOf("p", "h") && prose < 0 -> {
                    prose = depth
                    if (seenParagraph) append("\n")
                    seenParagraph = true
                }
                prose > 0 && ns == bookText -> when (name) {
                    "line-break" -> append("\n")
                    "tab" -> append("\t")
                    "s" -> {
                        val spaces = p.getAttributeValue(bookText, "c")?.toIntOrNull() ?: 1
                        if (spaces !in 1..4096) invalidBook()
                        append(" ".repeat(spaces))
                    }
                }
            }
            t == XmlPullParser.END_TAG -> when (depth) {
                ignored -> ignored = -1
                prose -> prose = -1
                cell -> {
                    val text = source ?: value.toString()
                    if (text.isNotEmpty()) {
                        if (column >= BOOK_MAX_COLUMNS || repeated > BOOK_MAX_COLUMNS - column) invalidBook()
                        if (text.length.toLong() * repeated > BOOK_MAX_TEXT) invalidBook()
                        while (row.size < column) row.add("")
                        repeat(repeated) { row.add(text) }
                    }
                    // LibreOffice emits millions of repeated trailing blank cells. No expansion.
                    column = (column.toLong() + repeated).coerceAtMost(BOOK_MAX_COLUMNS.toLong()).toInt()
                    cell = -1
                }
                rowAt -> {
                    if (row.isNotEmpty()) {
                        if (repeatRows > BOOK_MAX_ROWS) invalidBook()
                        if (pendingBlankRows > BOOK_MAX_ROWS) invalidBook()
                        repeat(pendingBlankRows.toInt()) {
                            val blank = emptyList<String>()
                            budget.allocate(blank)
                            rows.add(blank)
                        }
                        pendingBlankRows = 0
                        val saved = row.toList()
                        repeat(repeatRows) { budget.allocate(saved); rows += saved }
                    } else if (rows.isNotEmpty()) {
                        pendingBlankRows = (pendingBlankRows + repeatRows).coerceAtMost(BOOK_MAX_ROWS.toLong() + 1)
                    }
                    rowAt = -1
                }
                table -> {
                    if (rows.isNotEmpty()) sheets += LyricSheet(sheetName, rows.toList())
                    table = -1
                }
                body -> body = -1
            }
            prose > 0 && ignored < 0 && isText(t) -> append(p.text.orEmpty())
        }
    }
    return sheets
}

private fun odfTime(value: String): String? = try {
    if (value.length > 64) null else Duration.parse(value).takeIf { !it.isNegative }?.toMillis()?.let(::formatBookTime)
} catch (_: RuntimeException) { null }
