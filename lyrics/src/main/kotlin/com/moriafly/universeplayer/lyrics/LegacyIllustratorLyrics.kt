package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

private const val AI_FILE_LIMIT = 8 * 1024 * 1024
private const val AI_TEXT_LIMIT = 1024 * 1024
private const val AI_LITERAL_LIMIT = 256 * 1024
private const val AI_DOS_EPS = 0xc6d3d0c5.toInt()
private val aiCreator = Regex("""(?im)^%%Creator:[ \t]*(?:\()?Adobe[ \t]+Illustrator\b""")
private val aiMacEncoding = Regex("""(?im)^%%(?:DocumentEncoding|LanguageEncoding):[ \t]*(?:MacRoman|Macintosh)\b""")

/** Adobe Illustrator 7 file format §15. Reads literals only; no PostScript evaluation. */
internal fun decodeLegacyIllustratorLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 24..AI_FILE_LIMIT) return null
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val ascii = if (header.int == AI_DOS_EPS) {
        val from = header.int
        val length = header.int
        if (from < 30 || length <= 0 || from > bytes.size || length > bytes.size - from) return null
        String(bytes, from, length, Charsets.ISO_8859_1)
    } else String(bytes, Charsets.ISO_8859_1)
    if (!ascii.startsWith("%!PS-Adobe-") || !aiCreator.containsMatchIn(ascii.take(8192))) return null
    return IllustratorTextScanner(ascii).scan()
}

private class IllustratorTextScanner(private val source: String) {
    private val output = StringBuilder()
    private var position = 0
    private var lastNumber: Int? = null
    private var literal: ByteArray? = null
    private var objectText: StringBuilder? = null
    private var paintMode = 0
    private var group = 0
    private var embedded = 0
    private var setup = 0
    private var ascii85 = false
    private val encoding = if (aiMacEncoding.containsMatchIn(source.take(8192))) "x-MacRoman" else "windows-1252"

    fun scan(): String? {
        while (position < source.length) {
            val char = source[position++]
            when {
                ascii85 -> if (char == '~' && source.getOrNull(position) == '>') {
                    ++position
                    ascii85 = false
                }
                char.isAiSpace() -> Unit
                char == '%' -> if (!readComment(position - 1)) return null
                embedded > 0 || setup > 0 -> {
                    // Check DSC records only at the start of subsequent lines.
                    skipLine()
                }
                char == '(' -> {
                    val text = readLiteral() ?: return null
                    literal = text.takeIf { group == 0 }
                    lastNumber = null
                }
                char == '<' -> {
                    when (source.getOrNull(position)) {
                        '<' -> { ++position; group++; clearOperand() }
                        '~' -> { ++position; ascii85 = true; clearOperand() }
                        else -> {
                            val text = readHex() ?: return null
                            literal = text.takeIf { group == 0 }
                            lastNumber = null
                        }
                    }
                }
                char == '>' && source.getOrNull(position) == '>' -> {
                    ++position
                    if (group == 0) return null
                    --group
                    clearOperand()
                }
                char in "{[" -> {
                    if (++group > 64) return null
                    clearOperand()
                }
                char in "}]" -> {
                    if (group == 0) return null
                    --group
                    clearOperand()
                }
                char == ')' || char == '>' -> clearOperand()
                else -> {
                    val start = position - 1
                    while (position < source.length && !source[position].isAiDelimiter()) ++position
                    if (group == 0 && position - start < 64) {
                        if (!operator(source.substring(start, position))) return null
                    } else clearOperand()
                }
            }
        }
        if (embedded != 0 || setup != 0 || group != 0 || ascii85) return null
        return output.toString().trim().takeIf(String::isNotBlank)
    }

    private fun clearOperand() {
        literal = null
        lastNumber = null
    }

    private fun operator(name: String): Boolean {
        when (name) {
            "To" -> {
                if (lastNumber in 0..2 && objectText == null) {
                    objectText = StringBuilder()
                    paintMode = 0
                } else objectText = null
            }
            "TO" -> {
                objectText?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let {
                    if (output.length + it.length + 1 > AI_TEXT_LIMIT) return false
                    if (output.isNotEmpty()) output.append('\n')
                    output.append(it)
                }
                objectText = null
            }
            "Tr" -> if (lastNumber in 0..7) paintMode = lastNumber ?: 0
            "Tx", "Tj" -> {
                val active = objectText
                val value = literal
                if (active != null && value != null && paintMode != 3 && paintMode != 7) {
                    val text = decodeText(value)
                    if (output.length + active.length + text.length > AI_TEXT_LIMIT) return false
                    active.append(text)
                }
            }
        }
        literal = null
        lastNumber = name.toIntOrNull()
        return true
    }

    private fun decodeText(bytes: ByteArray): String {
        val text = if (encoding == "windows-1252") {
            try {
                bytes.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                String(bytes, Charset.forName("windows-1252"))
            }
        } else {
            val charset = runCatching { Charset.forName(encoding) }.getOrDefault(Charsets.ISO_8859_1)
            String(bytes, charset)
        }
        return text.replace("\r\n", "\n").replace('\r', '\n').filter {
            it == '\n' || it == '\t' || !it.isISOControl()
        }
    }

    private fun readComment(start: Int): Boolean {
        val end = lineEnding()
        val comment = source.substring(start, minOf(end, start + 160))
        position = end
        consumeNewline()
        when {
            comment.startsWith("%%BeginDocument:") -> if (++embedded > 16) return false
            comment.startsWith("%%EndDocument") -> if (embedded > 0) --embedded else return false
            embedded == 0 && (comment.startsWith("%%BeginProlog") || comment.startsWith("%%BeginSetup")) -> ++setup
            embedded == 0 && (comment.startsWith("%%EndProlog") || comment.startsWith("%%EndSetup")) ->
                if (setup > 0) --setup
            comment.startsWith("%%BeginBinary:") || comment.startsWith("%%BeginData:") -> {
                val args = comment.substringAfter(':').trim().split(Regex("""[ \t]+"""))
                val count = args.firstOrNull()?.toIntOrNull()?.takeIf { it in 0..source.length - position }
                    ?: return false
                if (args.any { it.equals("Lines", true) }) repeat(count) { skipLine() }
                else position += count
            }
        }
        return true
    }

    private fun lineEnding(): Int {
        var i = position
        while (i < source.length && source[i] != '\r' && source[i] != '\n') ++i
        return i
    }

    private fun skipLine() {
        position = lineEnding()
        consumeNewline()
    }

    private fun consumeNewline() {
        if (source.getOrNull(position) == '\r') ++position
        if (source.getOrNull(position) == '\n') ++position
    }

    private fun readLiteral(): ByteArray? {
        val text = ByteArrayOutputStream()
        var nesting = 1
        while (position < source.length) {
            if (text.size() >= AI_LITERAL_LIMIT) return null
            when (val char = source[position++]) {
                '(' -> { if (++nesting > 32) return null; text.write(char.code) }
                ')' -> if (--nesting == 0) return text.toByteArray() else text.write(char.code)
                '\r' -> { if (source.getOrNull(position) == '\n') ++position; text.write('\n'.code) }
                '\\' -> {
                    val escaped = source.getOrNull(position++) ?: return null
                    when (escaped) {
                        '\n' -> Unit
                        '\r' -> if (source.getOrNull(position) == '\n') ++position
                        in '0'..'7' -> {
                            var value = escaped - '0'
                            repeat(2) {
                                val next = source.getOrNull(position)
                                if (next != null && next in '0'..'7') {
                                    ++position
                                    value = value * 8 + (next - '0')
                                }
                            }
                            text.write(value)
                        }
                        'n' -> text.write('\n'.code)
                        'r' -> text.write('\r'.code)
                        't' -> text.write('\t'.code)
                        'b' -> text.write(8)
                        'f' -> text.write(12)
                        else -> text.write(escaped.code)
                    }
                }
                else -> text.write(char.code)
            }
        }
        return null
    }

    private fun readHex(): ByteArray? {
        val text = ByteArrayOutputStream()
        var half = -1
        while (position < source.length) {
            if (text.size() >= AI_LITERAL_LIMIT) return null
            val char = source[position++]
            if (char == '>') {
                if (half >= 0) text.write(half shl 4)
                return text.toByteArray()
            }
            if (char.isAiSpace()) continue
            val n = char.digitToIntOrNull(16) ?: return null
            if (half < 0) half = n else {
                text.write((half shl 4) or n)
                half = -1
            }
        }
        return null
    }
}

private fun Char.isAiSpace() = this in "\u0000 \t\u000C\r\n"
private fun Char.isAiDelimiter() = isAiSpace() || this in "()<>[]{}/%"
