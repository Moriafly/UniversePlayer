package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

private const val DELIMITED_BYTES = 1_048_576
private const val DELIMITED_ROWS = 12_001
private const val DELIMITED_COLUMNS = 128
private const val DELIMITED_CELL_CHARS = 8192
private const val DELIMITED_CELL_COUNT = 250_000

internal fun decodeDelimitedLyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 1..DELIMITED_BYTES) return null
    val delimiter = when (extension.lowercase(Locale.ROOT).removePrefix(".")) {
        "csv" -> ','
        "tsv" -> '\t'
        else -> return null
    }
    val utf16 = bytes.size >= 2 && ((bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
        (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()))
    val utf8Bom = bytes.size >= 3 && bytes[0] == 0xef.toByte() &&
        bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()
    val unicode = decodeDelimitedText(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8)
    if (unicode != null) return convertDelimitedText(unicode, delimiter)
    if (utf16 || utf8Bom) return null
    // Excel exports in some locales still use GB18030 or Windows-1252. Do not decode an ASCII header
    // followed by ambiguous bytes as GB18030 by default; use that path when the header supplies evidence.
    val gb = runCatching { Charset.forName("GB18030") }.getOrNull()?.let { decodeDelimitedText(bytes, it) }
    if (gb != null && gb.lineSequence().take(8).firstOrNull(String::isNotBlank)
            ?.any { it in '\u3400'..'\u9fff' } == true) {
        convertDelimitedText(gb, delimiter)?.let { return it }
    }
    val western = decodeDelimitedText(bytes, Charset.forName("windows-1252")) ?: return null
    return convertDelimitedText(western, delimiter)
}

private fun decodeDelimitedText(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}

private fun convertDelimitedText(source: String, delim: Char): String? {
    val text = source.removePrefix("\uFEFF")
    if (text.any { (it < ' ' && it != '\r' && it != '\n' && it != '\t') || it == '\uFFFE' || it == '\uFFFF' }) {
        return null
    }
    val rows = readDelimitedLyricRows(text, delim, true)
        ?: (if (delim == '\t') readDelimitedLyricRows(text, delim, false) else null)
        ?: return null
    return mapDelimitedLyricSheet(LyricSheet("lyrics", rows))
}

/** RFC 4180 CSV quoting, or the same quote syntax with tab delimiters for spreadsheet TSV. */
internal fun readDelimitedLyricRows(source: String, delimiter: Char, quotedCells: Boolean = true): List<List<String>>? {
    if (source.length > DELIMITED_BYTES || delimiter !in ",\t") return null
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var cells = 0
    var position = 0
    var active = false
    var closedQuote = false
    var rowBegun = false
    fun commitCell(): Boolean {
        if (row.size >= DELIMITED_COLUMNS || ++cells > DELIMITED_CELL_COUNT) return false
        row += cell.toString()
        cell.setLength(0)
        closedQuote = false
        return true
    }
    fun commitRow(): Boolean {
        if (rows.size >= DELIMITED_ROWS || !commitCell()) return false
        rows += row
        row = mutableListOf()
        rowBegun = false
        return true
    }
    while (position < source.length) {
        val c = source[position++]
        if (active) {
            when (c) {
                '"' -> if (source.getOrNull(position) == '"') {
                    position++
                    cell.append('"')
                } else {
                    active = false
                    closedQuote = true
                }
                '\r' -> {
                    if (source.getOrNull(position) == '\n') position++
                    cell.append('\n')
                }
                else -> cell.append(c)
            }
            if (cell.length > DELIMITED_CELL_CHARS) return null
            continue
        }
        when {
            c == delimiter -> {
                rowBegun = true
                if (!commitCell()) return null
            }
            c == '\n' || c == '\r' -> {
                if (c == '\r' && source.getOrNull(position) == '\n') position++
                if (!commitRow()) return null
            }
            closedQuote -> return null
            c == '"' && quotedCells -> {
                if (cell.isNotEmpty()) return null
                rowBegun = true
                active = true
            }
            else -> {
                rowBegun = true
                cell.append(c)
                if (cell.length > DELIMITED_CELL_CHARS) return null
            }
        }
    }
    if (active || rowBegun && !commitRow()) return null
    return rows
}
