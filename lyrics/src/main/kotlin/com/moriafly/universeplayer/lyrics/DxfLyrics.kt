package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Locale

private const val maxDxfBytes = 16 * 1024 * 1024
private const val maxCadLyricsBytes = 1_048_576
private const val maxDxfGroups = 1_000_000
private const val maxDxfEntities = 12_000
private val binaryDxfMagic = "AutoCAD Binary DXF\r\n\u001a\u0000".encodeToByteArray()
private val cadTextTypes = setOf("TEXT", "MTEXT", "ATTRIB")

// Autodesk DXF group pairs and entity records. Import only top-level drawing ENTITIES,
// not header text, uninstantiated block definitions, layer names, tags, nor custom XDATA.
internal fun decodeDxfLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 10..maxDxfBytes) return null
    val binary = bytes.size > binaryDxfMagic.size &&
        binaryDxfMagic.indices.all { bytes[it] == binaryDxfMagic[it] }
    return try {
        val groups = if (binary) BinaryDxfGroups(bytes) else AsciiDxfGroups(bytes)
        readDxfEntities(groups)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun badDxf(): Nothing = throw IllegalArgumentException("Malformed DXF")

private data class DxfGroup(val code: Int, val text: String = "")

private interface DxfGroups {
    fun next(): DxfGroup?
    fun hasTrailingData(): Boolean
}

// ISO-8859-1 acts as a non-lossy byte envelope until the HEADER's codepage is known.
private class AsciiDxfGroups(private val bytes: ByteArray) : DxfGroups {
    private var at = if (bytes.size >= 3 && bytes[0] == 0xef.toByte() &&
        bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) 3 else 0

    private fun line(): String {
        val start = at
        while (at < bytes.size && bytes[at] != 10.toByte() && bytes[at] != 13.toByte()) {
            if (bytes[at] == 0.toByte() || at - start >= 65_536) badDxf()
            at++
        }
        val end = at
        if (at < bytes.size && bytes[at] == 13.toByte()) at++
        if (at < bytes.size && bytes[at] == 10.toByte()) at++
        return bytes.copyOfRange(start, end).toString(Charsets.ISO_8859_1)
    }

    override fun next(): DxfGroup? {
        if (at >= bytes.size) return null
        val parsed = line().trim()
        if (parsed.isEmpty() && !hasTrailingData()) return null
        val code = parsed.toIntOrNull()?.takeIf { it in 0..1071 } ?: badDxf()
        if (at >= bytes.size) badDxf()
        return DxfGroup(code, line())
    }

    override fun hasTrailingData() = (at until bytes.size).any {
        when (bytes[it].toInt()) { 9, 10, 13, 26, 32 -> false; else -> true }
    }
}

private class BinaryDxfGroups(private val bytes: ByteArray) : DxfGroups {
    private var at = binaryDxfMagic.size
    // In R13+ the two-byte code 0 precedes "SECTION"; older binary archives
    // use one-byte group codes with 255 followed by a two-byte extended code.
    private val wide = bytes.getOrNull(at + 1) == 0.toByte()

    private fun take(count: Int): Int {
        if (count < 0 || count > bytes.size - at) badDxf()
        val start = at
        at += count
        return start
    }

    private fun octet() = bytes[take(1)].toInt() and 255
    private fun word() = octet() or (octet() shl 8)

    private fun text(): String {
        val start = at
        while (octet() != 0) if (at - start > 65_536) badDxf()
        return bytes.copyOfRange(start, at - 1).toString(Charsets.ISO_8859_1)
    }

    override fun next(): DxfGroup? {
        if (at == bytes.size) return null
        val code = if (wide) word() else octet().let { if (it == 255) word() else it }
        val contents = when (code) {
            in 0..9, 100, 102, 105, in 300..309, in 320..369, in 390..399, in 410..419,
            in 430..439, in 470..481, 999, in 1000..1003, 1005 -> text()
            in 10..59, in 110..149, in 160..169, in 210..239, in 460..469, in 1010..1059 -> {
                take(8); ""
            }
            in 60..79, in 170..179, in 270..289, in 370..389, in 400..409, in 1060..1070 ->
                word().toShort().toString()
            in 90..99, in 420..429, in 440..459, 1071 -> { take(4); "" }
            in 290..299 -> octet().toString()
            in 310..319, 1004 -> { take(octet()); "" }
            else -> badDxf()
        }
        return DxfGroup(code, contents)
    }

    override fun hasTrailingData() = (at until bytes.size).any { bytes[it] != 0.toByte() }
}

private fun readDxfEntities(groups: DxfGroups): String? {
    var section: String? = null
    var entity: String? = null
    var headerKey: String? = null
    var version: Int? = null
    var encoding: String? = null
    var inSectionName = false
    var encounteredEntities = false
    var sawEof = false
    var ignoredAttribute = false
    var count = 0
    var resultBytes = 0
    val assembled = StringBuilder()
    var sawTextGroup = false
    val output = ArrayList<String>()

    fun emit() {
        if (!ignoredAttribute && assembled.isNotEmpty()) {
            val text = cleanCadLyricText(
                decodeDxfString(assembled.toString(), version, encoding) ?: badDxf(),
                entity == "MTEXT",
            ).trim()
            if (text.isNotBlank()) {
                if (output.size >= maxDxfEntities) badDxf()
                resultBytes += text.encodeToByteArray().size + 1
                if (resultBytes > maxCadLyricsBytes) badDxf()
                output.add(text)
            }
        }
        assembled.clear()
        sawTextGroup = false
        ignoredAttribute = false
    }

    while (true) {
        val pair = groups.next() ?: break
        if (++count > maxDxfGroups) badDxf()
        val (code, raw) = pair
        if (code == 999) continue
        if (inSectionName) {
            if (code != 2 || raw.isBlank()) badDxf()
            section = raw.trim().uppercase(Locale.ROOT)
            if (section == "ENTITIES") encounteredEntities = true
            inSectionName = false
            continue
        }
        if (code == 0) {
            when (val type = raw.trim().uppercase(Locale.ROOT)) {
                "SECTION" -> {
                    if (section != null) badDxf()
                    inSectionName = true
                }
                "ENDSEC" -> {
                    if (section == null) badDxf()
                    if (section == "ENTITIES") emit()
                    section = null
                    entity = null
                    headerKey = null
                }
                "EOF" -> {
                    if (section != null || groups.hasTrailingData()) badDxf()
                    sawEof = true
                    break
                }
                else -> if (section == "ENTITIES") {
                    emit()
                    entity = type.takeIf { it in cadTextTypes }
                } else if (section == null) badDxf()
            }
        } else when (section) {
            "HEADER" -> when (code) {
                9 -> headerKey = raw.trim()
                1 -> if (headerKey == "\$ACADVER") version = raw.trim().removePrefix("AC").toIntOrNull()
                3 -> if (headerKey == "\$DWGCODEPAGE") encoding = raw.trim().uppercase(Locale.ROOT)
            }
            "ENTITIES" -> if (entity != null) {
                if (entity == "ATTRIB" && code == 70 && raw.trim().toIntOrNull()?.and(1) == 1)
                    ignoredAttribute = true
                if (code == 1 && !sawTextGroup || code == 3 && entity == "MTEXT" && !sawTextGroup) {
                    if (assembled.length + raw.length > maxCadLyricsBytes) badDxf()
                    assembled.append(raw)
                    if (code == 1) sawTextGroup = true
                }
            }
            null -> badDxf()
        }
    }
    return output.joinToString("\n").takeIf { sawEof && encounteredEntities && it.isNotBlank() }
}

private fun decodeDxfString(raw: String, version: Int?, encoding: String?): String? {
    val bytes = raw.toByteArray(Charsets.ISO_8859_1)
    val charsetName = when {
        (version ?: 0) >= 1021 -> "UTF-8"
        encoding == "UTF-8" || encoding == "UTF8" -> "UTF-8"
        encoding == "ANSI_932" || encoding == "DOS932" -> "windows-31j"
        encoding == "ANSI_936" || encoding == "GB2312" -> "GBK"
        encoding == "ANSI_949" -> "x-windows-949"
        encoding == "ANSI_950" || encoding == "BIG5" -> "Big5"
        encoding == "ANSI_874" -> "windows-874"
        encoding != null && encoding.matches(Regex("ANSI_125[0-8]")) ->
            "windows-" + encoding.substringAfter('_')
        encoding != null && encoding.matches(Regex("DOS(437|850|852|855|857|860|861|863|864|865|866|869)")) ->
            "IBM" + encoding.removePrefix("DOS")
        else -> null
    }
    fun decode(charset: Charset) = try {
        charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) { null }
    if (charsetName != null) return Charset.forName(charsetName).let(::decode)
    return decode(Charsets.UTF_8) ?: decode(Charset.forName("windows-1252"))
}

/** Shared DXF/DWG presentation stripping; does not evaluate CAD fields or formulas. */
internal fun cleanCadLyricText(source: String, multiline: Boolean): String = buildString {
    var i = 0
    var nextFieldEnd = -2
    var nextParameterEnd = -2
    while (i < source.length) {
        val c = source[i]
        when {
            c == '\\' && i + 6 < source.length && source.regionMatches(i + 1, "U+", 0, 2, ignoreCase = true) -> {
                val code = source.substring(i + 3, i + 7).toIntOrNull(16)
                if (code == null) append(source[i++]) else {
                    if (code >= 32) append(code.toChar())
                    i += 7
                }
            }
            c == '%' && source.startsWith("%<", i) -> {
                // An embedded CAD field is metadata/a formula, not visible lyric text.
                if (nextFieldEnd < i + 2 && nextFieldEnd != -1) nextFieldEnd = source.indexOf(">%", i + 2)
                if (nextFieldEnd >= 0) i = nextFieldEnd + 2 else append(source[i++])
            }
            c == '%' && source.startsWith("%%", i) && i + 2 < source.length -> {
                when (source[i + 2].lowercaseChar()) {
                    'd' -> append('°')
                    'p' -> append('±')
                    'c' -> append('⌀')
                    'u', 'o', 'k' -> Unit
                    '%' -> append('%')
                    else -> {
                        val value = source.substring(i + 2, minOf(i + 5, source.length))
                            .takeIf { it.length == 3 }?.toIntOrNull()
                        if (value != null && value in 32..255) { append(value.toChar()); i += 2 }
                        else { append(source[i++]); continue }
                    }
                }
                i += 3
            }
            multiline && c == '\\' && i + 1 < source.length -> {
                val code = source[i + 1]
                when (code) {
                    'P', 'X' -> append('\n')
                    '~' -> append(' ')
                    '\\', '{', '}' -> append(code)
                    'L', 'l', 'O', 'o', 'K', 'k' -> Unit
                    in "AaCcFfHhQqTtWwpS" -> {
                        if (nextParameterEnd < i + 2 && nextParameterEnd != -1)
                            nextParameterEnd = source.indexOf(';', i + 2)
                        val end = nextParameterEnd.takeIf { it >= 0 && it - i <= 4096 }
                        if (end == null) { append(source[i++]); continue }
                        if (code == 'S') {
                            val value = source.substring(i + 2, end).replace('^', '/').replace('#', '/')
                            append(value)
                        }
                        i = end + 1
                        continue
                    }
                    else -> { append(source[i++]); continue }
                }
                i += 2
            }
            multiline && (c == '{' || c == '}') -> i++
            c == '\r' -> {
                append('\n')
                i++
                if (source.getOrNull(i) == '\n') i++
            }
            else -> {
                if (c >= ' ' || c == '\n' || c == '\t') append(c)
                i++
            }
        }
    }
}
