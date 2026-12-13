package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.Inflater
import java.util.zip.ZipFile

internal const val SCI_BYTES = 8 * 1024 * 1024
internal const val SCI_TEXT = 1024 * 1024
internal const val SCI_ITEMS = 4096
internal val lyricNames = setOf("lyric", "lyrics", "caption", "captions")

/** Imports static text only; never materializes a Python object, evaluates a header, or follows a file reference. */
fun decodeScientificLyricFile(file: File, extension: String): String? = runCatching {
    if (file.length() !in 1L..SCI_BYTES.toLong()) return null
    val ext = extension.trimStart('.').lowercase()
    if (ext == "npz") return readNpz(file)
    val data = file.inputStream().use { it.readNBytes(SCI_BYTES + 1) }
    if (data.size > SCI_BYTES) return null
    when (ext) {
        "npy" -> readNpy(data)
        "mat" -> readMat(data)
        "nc" -> if (hdfSignature(data) >= 0) readHdfLyrics(data, netcdf4 = true) else readNetCdf(data)
        "h5", "hdf5" -> readHdfLyrics(data)
        else -> null
    }
}.getOrNull()

internal fun strictUtf8(bytes: ByteArray, offset: Int = 0, size: Int = bytes.size): String =
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, offset, size)).toString()

internal fun textRows(values: List<String>): String? {
    var count = 0
    val clean = values.map { value ->
        val line = value.trim { it.isWhitespace() || it == '\u0000' }
        if (line.any { it.code < 32 && it !in "\n\r\t" || it.code == 127 }) return null
        count += line.length + 1
        if (count > SCI_TEXT) return null
        line
    }
    return clean.joinToString("\n").trim().takeIf(String::isNotBlank)
}

internal class SciInput(val data: ByteArray, val le: Boolean = false, var pos: Int = 0, val end: Int = data.size) {
    fun read(width: Int): Long {
        require(width in 1..8 && pos >= 0 && pos <= end - width)
        var value = 0L
        repeat(width) {
            val i = if (le) width - 1 - it else it
            require(value <= Long.MAX_VALUE ushr 8)
            value = (value shl 8) or (data[pos + i].toLong() and 255)
        }
        pos += width
        return value
    }
    fun int(width: Int = 4): Int = read(width).also { require(it <= Int.MAX_VALUE) }.toInt()
    fun skip(length: Int) { require(length >= 0 && pos <= end - length); pos += length }
    fun bytes(length: Int): ByteArray {
        val start = pos
        skip(length)
        return data.copyOfRange(start, pos)
    }
    fun ascii(length: Int): String = bytes(length).toString(Charsets.US_ASCII)
    fun aligned(length: Int, to: Int) = ((to - (length % to)) % to)
}

private val npyStringType = Regex("([<>|=])([SU])([1-9][0-9]{0,5})")
private val npyKeyVal = Regex("""['"](descr|fortran_order|shape)['"]\s*:\s*('([^']*)'|"([^"]*)"|(True|False)|\(([0-9,\s]*)\))\s*,?""")
private val npyShape = Regex("""\s*(?:[0-9]{1,6}\s*,\s*(?:[0-9]{1,6}\s*,?\s*)?)?""")

private fun readNpy(bytes: ByteArray): String? {
    val input = SciInput(bytes, true)
    if (input.int(1) != 0x93 || input.ascii(5) != "NUMPY") return null
    val version = input.int(1)
    if (version !in 1..3 || input.int(1) != 0) return null
    val headerLength = input.int(if (version == 1) 2 else 4)
    if (headerLength !in 1..8192 || (input.pos + headerLength) % 16 != 0) return null
    val header = strictUtf8(input.bytes(headerLength))
    if (!header.endsWith('\n')) return null
    val dict = header.trim().takeIf { it.startsWith('{') && it.endsWith('}') }?.let { it.substring(1, it.lastIndex) } ?: return null
    val fields = mutableMapOf<String, MatchResult>()
    var position = 0
    for (match in npyKeyVal.findAll(dict)) {
        if (dict.substring(position, match.range.first).any { !it.isWhitespace() } ||
            fields.put(match.groupValues[1], match) != null) return null
        position = match.range.last + 1
    }
    if (dict.substring(position).any { !it.isWhitespace() } || fields.size != 3) return null
    val descr = fields["descr"] ?: return null
    val (order, type, count) = npyStringType.matchEntire(descr.groups[3]?.value ?: descr.groups[4]?.value ?: return null)?.destructured ?: return null
    val fortran = fields["fortran_order"]?.groups?.get(5)?.value ?: return null
    val shape = fields["shape"]?.groups?.get(6)?.value ?: return null
    if (!npyShape.matches(shape)) return null
    val dimensions = shape.split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty)?.toInt() }
    if (dimensions.any { it !in 1..SCI_ITEMS }) return null
    val entries = dimensions.fold(1, Int::times)
    val codeUnits = count.toInt()
    val width = codeUnits * if (type == "U") 4 else 1
    if (entries !in 1..SCI_ITEMS || width !in 1..SCI_TEXT || entries.toLong() * width != bytes.size - input.pos.toLong()) return null
    if (type == "U" && order == "|") return null
    val raw = SciInput(bytes, order == "<" || order == "=" && java.nio.ByteOrder.nativeOrder() == java.nio.ByteOrder.LITTLE_ENDIAN, input.pos)
    val values = List(entries) {
        if (type == "S") strictUtf8(raw.bytes(width)).trimEnd('\u0000')
        else buildString {
            repeat(codeUnits) {
                val cp = raw.int(4)
                require(cp <= 0x10ffff && cp !in 0xd800..0xdfff)
                appendCodePoint(cp)
            }
        }.trimEnd('\u0000')
    }
    val rows = if (dimensions.size == 2) {
        List(dimensions[0]) { row ->
            List(dimensions[1]) { col ->
                values[if (fortran == "True") col * dimensions[0] + row else row * dimensions[1] + col]
            }.joinToString(if (codeUnits == 1) "" else " ")
        }
    } else values
    return textRows(rows)
}

private fun readNpz(file: File): String? = ZipFile(file).use { zip ->
    if (zip.size() > SCI_ITEMS) return null
    val allowed = zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".npy") && it.name.removeSuffix(".npy") in lyricNames }.toList()
    if (allowed.size != 1) return null
    val entry = allowed.single()
    if (entry.size !in 1L..SCI_BYTES.toLong()) return null
    val bytes = zip.getInputStream(entry).use { it.readNBytes(entry.size.toInt() + 1) }
    if (bytes.size.toLong() != entry.size) return null
    readNpy(bytes)
}

private fun readNetCdf(bytes: ByteArray): String? {
    val input = SciInput(bytes)
    if (input.ascii(3) != "CDF") return null
    val version = input.int(1)
    if (version !in 1..2) return null
    val recordCount = input.read(4)
    fun count(expected: Int): Int {
        val tag = input.int()
        val size = input.int()
        require(size in 0..SCI_ITEMS && (tag == expected || tag == 0 && size == 0))
        return size
    }
    fun name(): String {
        val length = input.int()
        require(length in 1..1024)
        val decoded = strictUtf8(input.bytes(length))
        input.skip(input.aligned(length, 4))
        return decoded
    }
    fun attributes() {
        repeat(count(12)) {
            name()
            val width = when (input.int()) { 1, 2 -> 1; 3 -> 2; 4, 5 -> 4; 6 -> 8; else -> error("nc type") }
            val values = input.int()
            require(values <= SCI_BYTES / width)
            val length = width * values
            input.skip(length + input.aligned(length, 4))
        }
    }
    val sizes = List(count(10)) { name(); input.int() }
    attributes()
    data class Variable(val name: String, val shape: List<Int>, val type: Int, val length: Long, val offset: Long)
    val vars = List(count(11)) {
        val variableName = name()
        val rank = input.int()
        require(rank in 0..128)
        val shape = List(rank) { sizes[input.int()] }
        attributes()
        Variable(variableName, shape, input.int(), input.read(4), input.read(if (version == 1) 4 else 8))
    }
    val target = vars.singleOrNull { it.name in lyricNames && it.type == 2 } ?: return null
    val shape = target.shape
    if (shape.size !in 1..2 || shape.drop(1).any { it <= 0 }) return null
    val isRecord = shape.first() == 0
    val rows = if (isRecord) {
        if (recordCount !in 1L..SCI_ITEMS.toLong()) return null
        recordCount.toInt()
    } else if (shape.size == 1) 1 else shape.first()
    val columns = if (isRecord && shape.size == 1) 1 else shape.last()
    if (rows !in 1..SCI_ITEMS || columns !in 1..SCI_TEXT || rows.toLong() * columns > SCI_TEXT) return null
    val length = if (isRecord) columns else rows * columns
    val advertised = length.toLong() + input.aligned(length, 4)
    val singleRecordVariable = isRecord && vars.count { it.shape.firstOrNull() == 0 } == 1
    if ((target.length != advertised && !(singleRecordVariable && target.length == length.toLong())) ||
        target.offset !in input.pos.toLong()..bytes.size.toLong()) return null
    val stride = if (isRecord) {
        val recordVars = vars.filter { it.shape.firstOrNull() == 0 }
        if (recordVars.size == 1) columns.toLong() else recordVars.sumOf(Variable::length)
    } else columns.toLong()
    if (stride < columns || stride > bytes.size) return null
    if (isRecord && shape.size == 1) {
        val chars = ByteArray(rows) { row ->
            val offset = target.offset + row * stride
            require(offset < bytes.size)
            bytes[offset.toInt()]
        }
        return textRows(listOf(strictUtf8(chars)))
    }
    return textRows(List(rows) { row ->
        val start = target.offset + row * stride
        require(start <= bytes.size - columns)
        strictUtf8(bytes, start.toInt(), columns)
    })
}

private data class MatElement(val type: Int, val content: SciInput)

private fun matElement(input: SciInput): MatElement {
    val smallTag = input.read(4)
    // Small tags store count in the high half of the integer in little endian, low half in big endian.
    // With big endian an ordinary 32-bit type uses its low half; a non-zero high half identifies a small tag.
    val small = smallTag ushr 16 != 0L
    val type = if (small && !input.le) (smallTag ushr 16).toInt() else (smallTag and 0xffff).toInt()
    val length = if (small) (if (input.le) smallTag ushr 16 else smallTag and 0xffff).toInt() else input.int()
    require(type in 1..18 && (!small || length in 1..4))
    val start = input.pos
    input.skip(length)
    // MATLAB-compressed elements and scipy savemat's miCOMPRESSED omit ordinary data padding.
    if (small) input.skip(4 - length) else if (type != 15) input.skip(input.aligned(length, 8))
    return MatElement(type, SciInput(input.data, input.le, start, start + length))
}

private fun readMat(bytes: ByteArray): String? {
    if (bytes.size <= 128 || !bytes.copyOfRange(0, 116).toString(Charsets.US_ASCII).startsWith("MATLAB 5.0 MAT-file")) return null
    val little = when (bytes.copyOfRange(126, 128).toString(Charsets.US_ASCII)) { "IM" -> true; "MI" -> false; else -> return null }
    if (SciInput(bytes, little, 124).int(2) != 0x0100) return null
    var stages = 0
    var budget = SCI_BYTES
    var lyric: String? = null
    fun inspect(input: SciInput, allowCompressed: Boolean) {
        while (input.pos < input.end) {
            require(++stages <= SCI_ITEMS)
            val entry = matElement(input)
            if (entry.type == 15 && allowCompressed) {
                val inflater = Inflater()
                try {
                    val c = entry.content
                    inflater.setInput(c.data, c.pos, c.end - c.pos)
                    val out = ByteArrayOutputStream()
                    val scratch = ByteArray(8192)
                    while (!inflater.finished()) {
                        val n = inflater.inflate(scratch)
                        require((n > 0 || inflater.finished()) && n <= budget)
                        budget -= n
                        out.write(scratch, 0, n)
                    }
                    require(inflater.remaining == 0)
                    inspect(SciInput(out.toByteArray(), input.le), false)
                } finally { inflater.end() }
            } else if (entry.type == 14) {
                val matrix = entry.content
                val flags = matElement(matrix)
                if (flags.type != 6 || flags.content.end - flags.content.pos != 8) continue
                val classFlags = flags.content.read(4).toInt()
                val dimensions = matElement(matrix)
                val name = matElement(matrix)
                if (name.type != 1 || name.content.end - name.content.pos !in 1..128) continue
                val key = name.content.ascii(name.content.end - name.content.pos)
                if (key !in lyricNames || classFlags and 0xff != 4 || classFlags and 0x800 != 0) continue
                require(dimensions.type == 5 && dimensions.content.end - dimensions.content.pos == 8)
                val rows = dimensions.content.int()
                val columns = dimensions.content.int()
                require(rows in 1..SCI_ITEMS && columns in 1..SCI_TEXT && rows.toLong() * columns <= SCI_TEXT)
                val data = matElement(matrix)
                val charData = data.content
                val length = rows * columns
                val chars = when (data.type) {
                    1, 2, 16 -> {
                        val decoded = strictUtf8(charData.bytes(charData.end - charData.pos))
                        require(decoded.codePointCount(0, decoded.length) == length)
                        decoded.codePoints().toArray()
                    }
                    4, 17, 18 -> {
                        val width = if (data.type == 18) 4 else 2
                        require(charData.end - charData.pos == length * width)
                        IntArray(length) { charData.int(width) }
                    }
                    else -> error("unsupported MAT char encoding")
                }
                val text = textRows(List(rows) { row -> buildString {
                    repeat(columns) { column ->
                        val cp = chars[column * rows + row]
                        require(cp <= 0x10ffff)
                        if (cp <= 0xffff) append(cp.toChar()) else appendCodePoint(cp)
                    }
                } })
                require(lyric == null)
                lyric = text
            }
        }
    }
    inspect(SciInput(bytes, little, 128), true)
    return lyric?.takeIf { value -> Charsets.UTF_8.newEncoder().canEncode(value) }
}
