package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** After Effects binary project; accepts only RIFF/RIFX Egg! Source Text document streams. */
internal fun decodeAfterEffectsProjectLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 12..(32 * 1024 * 1024) || bytes.tag(8) != "Egg!") return null
    val big = when (bytes.tag(0)) { "RIFX" -> true; "RIFF" -> false; else -> return null }
    fun length(at: Int): Int? {
        val raw = (0..3).map { (bytes[at + it].toInt() and 255).toLong() }
        val n = if (big) raw.fold(0L) { a, b -> a * 256 + b } else raw.asReversed().fold(0L) { a, b -> a * 256 + b }
        return n.takeIf { it <= bytes.size }?.toInt()
    }
    val limit = (length(4) ?: return null) + 8
    if (limit !in 12..bytes.size) return null
    val output = linkedSetOf<String>()
    var retained = 0
    var chunks = 0
    fun walk(from: Int, until: Int, depth: Int): Boolean {
        if (depth >= 48) return false
        var pos = from
        while (pos < until) {
            if (until - pos < 8 || ++chunks > 100_000) return false
            val size = length(pos + 4) ?: return false
            val start = pos + 8
            if (size > until - start) return false
            val end = start + size
            when (bytes.tag(pos)) {
                "LIST" -> {
                    if (size < 4) return false
                    if (bytes.tag(start) == "btdk") {
                        if (size > 512 * 1024) return false
                        val documents = CosTextTree(bytes, start + 4, end).documents()
                        for (line in documents) {
                            if (line.isNotBlank() && output.add(line)) retained += line.length
                            if (output.size > 10_000 || retained > 512 * 1024) return false
                        }
                    } else if (!walk(start + 4, end, depth + 1)) return false
                }
                "tdsn", "fnam", "pdnm" -> if (!walk(start, end, depth + 1)) return false
            }
            pos = end + (size and 1)
        }
        return pos == until
    }
    if (!walk(12, limit, 0)) return null
    return output.joinToString("\n").takeIf(String::isNotBlank)
}

private fun ByteArray.tag(index: Int) = String(this, index, 4, Charsets.ISO_8859_1)

private class CosTextTree(private val data: ByteArray, private var position: Int, private val end: Int) {
    private class Invalid : Exception()
    private var tokens = 0
    private fun at() = if (position < end) (data[position].toInt() and 255).toChar() else '\u0000'
    private fun take(c: Char): Boolean = (position < end && at() == c).also { if (it) position++ }
    private fun requireChar(c: Char) { if (!take(c)) throw Invalid() }
    private fun whitespace() {
        while (position < end) {
            when (at()) {
                '\u0000', '\u000c', ' ', '\r', '\n', '\t' -> position++
                '%' -> while (position < end && at() != '\n' && at() != '\r') position++
                else -> return
            }
        }
    }
    private fun tokenEnd(c: Char) = c <= ' ' || c in "/[]()<>%"
    private fun word(): String {
        val start = position
        while (position < end && !tokenEnd(at())) position++
        if (position == start || position - start > 128) throw Invalid()
        return String(data, start, position - start, Charsets.ISO_8859_1)
    }
    private fun objectMap(depth: Int, wrapped: Boolean): Map<String, Any?> {
        val output = linkedMapOf<String, Any?>()
        while (true) {
            whitespace()
            if (wrapped && take('>')) { requireChar('>'); break }
            if (!wrapped && position == end) break
            requireChar('/')
            val key = word()
            if (key in output) throw Invalid()
            output[key] = value(depth + 1)
        }
        return output
    }
    private fun value(depth: Int): Any? {
        if (++tokens > 50_000 || depth > 48) throw Invalid()
        whitespace()
        return when {
            take('[') -> buildList {
                while (true) { whitespace(); if (take(']')) break; add(value(depth + 1)) }
            }
            take('<') -> if (take('<')) objectMap(depth, true) else readHex()
            take('(') -> readLiteral()
            take('/') -> { word(); null }
            else -> { word(); null }
        }
    }
    private fun readHex(): String? {
        val out = ByteArrayOutputStream()
        var upper = -1
        while (!take('>')) {
            if (position >= end || out.size() > 65536) throw Invalid()
            val c = at()
            position++
            if (c.isWhitespace()) continue
            val digit = c.digitToIntOrNull(16) ?: throw Invalid()
            if (upper < 0) upper = digit else { out.write(upper * 16 + digit); upper = -1 }
        }
        if (upper >= 0) out.write(upper * 16)
        return visibleBytes(out.toByteArray())
    }
    private fun readLiteral(): String? {
        val out = ByteArrayOutputStream()
        var nested = 1
        while (position < end) {
            val c = at()
            position++
            if (c == '\\') {
                if (position >= end) throw Invalid()
                val next = at()
                position++
                when (next) {
                    '\r' -> take('\n')
                    '\n' -> Unit
                    'n' -> out.write(10)
                    'r' -> out.write(13)
                    't' -> out.write(9)
                    'b' -> out.write(8)
                    'f' -> out.write(12)
                    in '0'..'7' -> {
                        var oct = next - '0'
                        repeat(2) { if (at() in '0'..'7') { oct = oct * 8 + (at() - '0'); position++ } }
                        out.write(oct)
                    }
                    else -> out.write(next.code)
                }
            } else {
                if (c == '(') nested++
                if (c == ')' && nested == 1) return visibleBytes(out.toByteArray())
                if (c == ')') nested--
                out.write(c.code)
            }
            if (out.size() > 65536) throw Invalid()
        }
        throw Invalid()
    }
    private fun visibleBytes(bytes: ByteArray): String? = try {
        val charset = if (bytes.size >= 2 && ((bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) ||
                (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()))
        ) Charsets.UTF_16 else Charsets.UTF_8
        charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            .replace("\r\n", "\n").replace('\r', '\n').takeIf { '\u0000' !in it }?.trim()
    } catch (_: CharacterCodingException) { null }

    fun documents(): List<String> {
        return try {
            whitespace()
            val root = if (at() == '/') objectMap(0, false) else value(0) as? Map<*, *> ?: return emptyList()
            val folder = root["1"] as? Map<*, *> ?: return emptyList()
            val entries = folder["1"] as? List<*> ?: return emptyList()
            entries.mapNotNull { entry ->
                val appearance = (entry as? Map<*, *>)?.get("0") as? Map<*, *>
                appearance?.get("0") as? String
            }
        } catch (_: Invalid) { emptyList() }
    }
}
