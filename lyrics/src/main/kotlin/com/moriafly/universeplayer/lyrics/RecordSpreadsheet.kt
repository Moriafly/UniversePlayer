package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.Adler32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val recordFileLimit = 16 * 1024 * 1024
private const val recordBlockLimit = 4 * 1024 * 1024
private const val recordCellLimit = 256 * 1024
private const val recordRowLimit = 20_000
private const val recordColumnLimit = 256
private const val recordCellCountLimit = 250_000

internal fun readRecordSpreadsheet(file: File, extension: String): List<LyricSheet> = try {
    if (!file.isFile || file.length() !in 1L..recordFileLimit.toLong()) emptyList() else {
        val bytes = file.inputStream().use { input ->
            ByteArrayOutputStream().use { output ->
                val chunk = ByteArray(8192)
                while (true) {
                    val amount = input.read(chunk)
                    if (amount < 0) break
                    require(amount > 0 && amount <= recordFileLimit - output.size())
                    output.write(chunk, 0, amount)
                }
                output.toByteArray()
            }
        }
        if (bytes.size > recordFileLimit) emptyList()
        else when (extension.lowercase().removePrefix(".")) {
            "avro" -> readAvroRecordSheet(bytes, file.nameWithoutExtension)
            "dbf" -> readDbfRecordSheet(bytes, file.nameWithoutExtension)
            else -> null
        }?.let(::listOf) ?: emptyList()
    }
} catch (_: IOException) {
    emptyList()
} catch (_: IllegalArgumentException) {
    emptyList()
} catch (_: JSONException) {
    emptyList()
} catch (_: DataFormatException) {
    emptyList()
}

private class AvroBudget(var values: Int = 0)

private class AvroReader(private val bytes: ByteArray, private val budget: AvroBudget = AvroBudget()) {
    private var offset = 0
    fun checkValue(depth: Int) { require(depth <= 24 && ++budget.values <= 500_000) }
    val remaining: Int get() = bytes.size - offset
    fun take(count: Int): ByteArray {
        require(count in 0..remaining)
        val start = offset
        offset += count
        return bytes.copyOfRange(start, offset)
    }
    fun skip(count: Int) { require(count in 0..remaining); offset += count }
    fun byte(): Int {
        require(remaining > 0)
        return bytes[offset++].toInt() and 255
    }
    fun long(): Long {
        var value = 0L
        repeat(10) { i ->
            val next = byte()
            if (i == 9) require(next <= 1)
            value = value or ((next and 127).toLong() shl (i * 7))
            if (next and 128 == 0) return (value ushr 1) xor -(value and 1)
        }
        throw IllegalArgumentException("Malformed Avro integer")
    }
    fun size(limit: Int): Int = long().also { require(it in 0L..limit.toLong()) }.toInt()
    fun string(): String = take(size(recordCellLimit)).decodeToString(throwOnInvalidSequence = true)
    fun float(): Float = ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).float
    fun double(): Double = ByteBuffer.wrap(take(8)).order(ByteOrder.LITTLE_ENDIAN).double
    fun raw(): ByteArray = take(size(recordCellLimit))

    fun blocks(maximum: Int, read: () -> Unit) {
        var used = 0
        while (true) {
            val count = long()
            if (count == 0L) break
            require(count in -maximum.toLong()..maximum.toLong())
            val total = if (count < 0L) -count else count
            require(total <= maximum - used)
            val declared = if (count < 0) size(remaining) else null
            val before = remaining
            repeat(total.toInt()) { read() }
            require(declared == null || before - remaining == declared)
            used += total.toInt()
        }
    }
}

private sealed interface RecordField {
    fun read(input: AvroReader, depth: Int = 0): String
    enum class Primitive : RecordField {
        NULL, BOOLEAN, INT, LONG, FLOAT, DOUBLE, BYTES, STRING;
        override fun read(input: AvroReader, depth: Int): String {
            input.checkValue(depth)
            return when (this) {
            NULL -> ""
            BOOLEAN -> input.byte().let { require(it in 0..1); (it == 1).toString() }
            INT -> input.long().also { require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) }.toString()
            LONG -> input.long().toString()
            FLOAT -> input.float().takeIf(Float::isFinite)?.toString().orEmpty()
            DOUBLE -> input.double().takeIf(Double::isFinite)?.toString().orEmpty()
            BYTES -> { input.skip(input.size(recordCellLimit)); "" }
            STRING -> input.string()
            }
        }
    }
    data class Union(val options: List<RecordField>) : RecordField {
        override fun read(input: AvroReader, depth: Int): String {
            input.checkValue(depth)
            return options[input.size(options.lastIndex)].read(input, depth + 1)
        }
    }
    data class NestedRecord(val fields: List<Pair<String, RecordField>>) : RecordField {
        override fun read(input: AvroReader, depth: Int): String {
            input.checkValue(depth)
            fields.forEach { (_, type) -> type.read(input, depth + 1) }
            return ""
        }
    }
    data class Enum(val values: List<String>) : RecordField {
        override fun read(input: AvroReader, depth: Int): String {
            input.checkValue(depth)
            return values[input.size(values.lastIndex)]
        }
    }
    data class Fixed(val size: Int) : RecordField {
        override fun read(input: AvroReader, depth: Int): String {
            input.checkValue(depth)
            input.skip(size)
            return ""
        }
    }
    data class Collection(val item: RecordField, val map: Boolean) : RecordField {
        override fun read(input: AvroReader, depth: Int): String {
            input.checkValue(depth)
            input.blocks(2_000) {
                if (map) input.skip(input.size(recordCellLimit))
                item.read(input, depth + 1)
            }
            return ""
        }
    }
}

private val primitiveTypes = RecordField.Primitive.entries.associateBy { it.name.lowercase() }
private fun parseAvroType(value: Any, depth: Int, known: MutableMap<String, RecordField>): RecordField {
    require(depth <= 20)
    return when (value) {
        is String -> primitiveTypes[value] ?: known[value] ?: throw IllegalArgumentException("Unknown type")
        is JSONArray -> {
            require(value.length() in 1..32)
            RecordField.Union((0 until value.length()).map { parseAvroType(value.get(it), depth + 1, known) })
        }
        is JSONObject -> {
            fun nested(key: String): RecordField = parseAvroType(value.get(key), depth + 1, known)
            val type = value.get("type")
            val parsed = when (type) {
                "record" -> {
                    val fields = value.getJSONArray("fields")
                    require(fields.length() in 1..recordColumnLimit)
                    RecordField.NestedRecord((0 until fields.length()).map {
                        val field = fields.getJSONObject(it)
                        field.getString("name") to parseAvroType(field.get("type"), depth + 1, known)
                    })
                }
                "enum" -> {
                    val symbols = value.getJSONArray("symbols")
                    require(symbols.length() in 1..512)
                    RecordField.Enum((0 until symbols.length()).map(symbols::getString))
                }
                "fixed" -> RecordField.Fixed(value.getInt("size").also { require(it in 0..recordCellLimit) })
                "array" -> RecordField.Collection(nested("items"), false)
                "map" -> RecordField.Collection(nested("values"), true)
                else -> parseAvroType(type, depth + 1, known)
            }
            if (type in setOf("record", "enum", "fixed")) {
                val name = value.getString("name")
                known[name] = parsed
                val ns = value.optString("namespace")
                if (ns.isNotEmpty() && '.' !in name) known[ns + "." + name] = parsed
            }
            parsed
        }
        else -> throw IllegalArgumentException("Malformed schema")
    }
}

private fun validateJsonDepth(text: String) {
    var depth = 0
    var quoted = false
    var escaped = false
    for (char in text) {
        if (quoted) {
            if (escaped) escaped = false
            else if (char == '\\') escaped = true
            else if (char == '"') quoted = false
        } else when (char) {
            '"' -> quoted = true
            '{', '[' -> require(++depth <= 40)
            '}', ']' -> require(--depth >= 0)
        }
    }
    require(!quoted && depth == 0)
}

private fun readAvroRecordSheet(bytes: ByteArray, name: String): LyricSheet? {
    val input = AvroReader(bytes)
    if (!input.take(4).contentEquals(byteArrayOf(79, 98, 106, 1))) return null
    val metadata = mutableMapOf<String, ByteArray>()
    input.blocks(64) {
        val key = input.string()
        val value = input.raw()
        if (key == "avro.schema" || key == "avro.codec") metadata[key] = value
    }
    val schema = metadata["avro.schema"]?.decodeToString(throwOnInvalidSequence = true) ?: return null
    validateJsonDepth(schema)
    val columns = (parseAvroType(JSONObject(schema), 0, HashMap()) as? RecordField.NestedRecord)?.fields ?: return null
    val codec = metadata["avro.codec"]?.decodeToString(throwOnInvalidSequence = true) ?: "null"
    if (codec != "null" && codec != "deflate") return null
    val sync = input.take(16)
    val rows = mutableListOf(columns.map { it.first })
    var payloadBytes = 0L
    val budget = AvroBudget()
    val rowLimit = minOf(recordRowLimit, recordCellCountLimit / columns.size)
    while (input.remaining > 0) {
        val count = input.size(rowLimit - rows.size + 1)
        require(count > 0)
        val stored = input.take(input.size(recordBlockLimit))
        val payload = if (codec == "deflate") inflateAvroBlock(stored) else stored
        payloadBytes += payload.size
        require(payloadBytes <= recordFileLimit)
        val block = AvroReader(payload, budget)
        repeat(count) { rows += columns.map { (_, field) -> field.read(block) } }
        require(block.remaining == 0 && input.take(16).contentEquals(sync))
    }
    return LyricSheet(name, rows).takeIf { rows.size > 1 }
}

private fun inflateAvroBlock(stored: ByteArray): ByteArray {
    val inflater = Inflater(true)
    try {
        inflater.setInput(stored)
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (!inflater.finished()) {
            val count = inflater.inflate(chunk)
            require((count > 0 || inflater.finished()) && count <= recordBlockLimit - output.size())
            output.write(chunk, 0, count)
        }
        val payload = output.toByteArray()
        require(inflater.finished())
        // Apache Avro Python releases cutting zlib data with [2:-1] leave three Adler32 bytes.
        if (inflater.remaining != 0) {
            require(inflater.remaining == 3)
            val checksum = Adler32().apply { update(payload) }.value
            for (i in 0..2) require((stored[stored.size - 3 + i].toInt() and 255) ==
                ((checksum shr ((3 - i) * 8)).toInt() and 255))
        }
        return payload
    } finally {
        inflater.end()
    }
}

private data class DbfField(val name: String, val kind: Char, val width: Int, val offset: Int)
private val dbfVersions = setOf(0x02, 0x03, 0x04, 0x05, 0x30, 0x31, 0x32, 0x43, 0x63, 0x83, 0x8b, 0xcb, 0xf5)
private val dbfCodePages = mapOf(
    0x01 to "IBM437", 0x02 to "IBM850", 0x03 to "windows-1252", 0x57 to "windows-1252",
    0x64 to "IBM852", 0x65 to "IBM866", 0x66 to "IBM865", 0x67 to "IBM861",
    0x6a to "IBM737", 0x6b to "IBM857", 0x78 to "Big5", 0x79 to "EUC-KR",
    0x7a to "GBK", 0x7b to "Shift_JIS", 0x7c to "windows-874",
    0xc8 to "windows-1250", 0xc9 to "windows-1251", 0xca to "windows-1254", 0xcb to "windows-1253",
)

private fun readDbfRecordSheet(bytes: ByteArray, name: String): LyricSheet? {
    if (bytes.size < 33) return null
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val version = bytes[0].toInt() and 255
    if (version !in dbfVersions || version == 0x02) return null // dBASE II has a different header.
    val foxPro = version == 0x30 || version == 0x31 || version == 0x32 || version == 0xf5
    val count = buffer.getInt(4)
    val header = buffer.getShort(8).toInt() and 65535
    val record = buffer.getShort(10).toInt() and 65535
    require(count in 0..recordRowLimit && header in 33..bytes.size && record > 1)
    require(header.toLong() + count.toLong() * record <= bytes.size)
    val charset = dbfCodePages[bytes[29].toInt() and 255]?.let { key ->
        runCatching { Charset.forName(key) }.getOrNull()
    }
    val fields = mutableListOf<DbfField>()
    var descriptor = 32
    var offset = 1
    while (descriptor < header && bytes[descriptor] != 13.toByte()) {
        require(descriptor + 32 <= header && fields.size < recordColumnLimit)
        val rawName = bytes.copyOfRange(descriptor, descriptor + 11)
        val fieldName = dbfText(rawName, charset)
        val fieldType = (bytes[descriptor + 11].toInt() and 255).toChar()
        val width = bytes[descriptor + 16].toInt() and 255
        require(fieldName.isNotEmpty() && width > 0 && offset + width <= record)
        fields += DbfField(fieldName, fieldType, width, offset)
        offset += width
        descriptor += 32
    }
    require(descriptor < header && bytes[descriptor] == 13.toByte() && fields.isNotEmpty())
    require((count + 1L) * fields.size <= recordCellCountLimit)
    val rows = mutableListOf(fields.map { it.name })
    repeat(count) { row ->
        val start = header + row * record
        if (bytes[start] == 42.toByte()) return@repeat
        require(bytes[start] == 32.toByte())
        rows += fields.map { field ->
            val cell = start + field.offset
            when (field.kind) {
                'C', 'N', 'F', 'D', 'L' -> dbfText(bytes.copyOfRange(cell, cell + field.width), charset)
                'I', '+' -> if (field.width == 4) buffer.getInt(cell).toString() else ""
                'B', 'O' -> if (foxPro && field.width == 8) {
                    buffer.getDouble(cell).takeIf(Double::isFinite)?.toString().orEmpty()
                } else ""
                'Y' -> if (foxPro && field.width == 8) java.math.BigDecimal.valueOf(buffer.getLong(cell), 4).toPlainString() else ""
                'T' -> if (foxPro && field.width == 8) {
                    val julianDay = buffer.getInt(cell)
                    val millis = buffer.getInt(cell + 4)
                    if (julianDay > 0 && millis in 0 until 86_400_000) {
                        val date = java.time.LocalDate.ofEpochDay(julianDay.toLong() - 2440588)
                        date.atStartOfDay().plusNanos(millis * 1_000_000L).toString()
                    } else ""
                } else ""
                else -> "" // Memo/general/blob fields are references, not inline text.
            }
        }
    }
    return LyricSheet(name, rows).takeIf { rows.size > 1 }
}

private fun dbfText(bytes: ByteArray, available: Charset?): String {
    val length = bytes.indexOf(0).takeIf { it >= 0 } ?: bytes.size
    val text = if (available != null) {
        String(bytes, 0, length, available)
    } else {
        try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, 0, length)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            String(bytes, 0, length, Charset.forName("windows-1252"))
        }
    }
    return text.trim()
}
