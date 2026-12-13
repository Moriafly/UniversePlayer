// Native MUS framing cross-checked against jsawruk/finale-file-parser at 2ce42f401e25141c1c183b6cbc8537fec2e8ca3a. Upstream notice follows.
// MIT License
//
// Copyright (c) 2026 jsawruk
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.

package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.Inflater

private const val MUS_INPUT_LIMIT = 8 * 1024 * 1024
private const val MUS_EXPANDED_LIMIT = 8 * 1024 * 1024
private const val MUS_TEXT_LIMIT = 2 * 1024 * 1024
private const val MUS_LYRIC_LIMIT = 1024 * 1024
private val musSignature = "ENIGMA BINARY FILE".toByteArray(Charsets.US_ASCII)
private val musSongBanner = Regex("""^Finale\(R\)\s+(\d{4})\b""")
private val musLyricRecord = Regex("""\^(verse|chorus|section)\(([0-9]{1,5})\)""")
private val musTextCommand = Regex("""\^[a-zA-Z]+\([^()\r\n]{0,256}\)""")

/** Import strictly tagged lyrics from a native legacy Finale file, not from a renamed MUSX. */
fun decodeNativeFinaleMusLyrics(data: ByteArray): String? = runCatching {
    if (data.size !in 0xa0..MUS_INPUT_LIMIT || !musSignature.indices.all { data[it] == musSignature[it] }) return null
    val banner = String(data, 0x20, 0x40, Charsets.ISO_8859_1).substringBefore('\u0000')
    val year = musSongBanner.find(banner)?.groupValues?.get(1)?.toIntOrNull()
    val mac = String(data, 0x74, 3, Charsets.US_ASCII) == "MAC"
    val compressedText = if (year?.let { it <= 2005 } ?: isFinaleDcl(data)) {
        readFinaleDclLyricsPool(data)
    } else {
        readFinaleZlibLyricsPool(data)
    } ?: return null
    readFinaleLyricTags(compressedText, mac)
}.getOrNull()

private fun ByteArray.musU(at: Int, size: Int, little: Boolean): Int {
    require(at in 0..this.size - size)
    var value = 0L
    repeat(size) { i -> value = (value shl 8) or (this[at + if (little) size - 1 - i else i].toLong() and 255) }
    require(value <= Int.MAX_VALUE)
    return value.toInt()
}

private fun isFinaleDcl(data: ByteArray): Boolean =
    data.size >= 0x20c && (data.musU(0x200, 2, true) == 15 || data.musU(0x200, 2, false) == 15) &&
        data.musU(0x20a, 1, true) in 0..1 && data.musU(0x20b, 1, true) in 4..6

private fun readFinaleDclLyricsPool(data: ByteArray): ByteArray? {
    if (!isFinaleDcl(data)) return null
    val little = data.musU(0x200, 2, true) == 15
    var at = 0x200
    var payload: ByteArray? = null
    for (expected in 15..18) {
        if (data.musU(at, 2, little) != expected) return null
        val length = data.musU(at + 2, 4, little)
        if (length !in 6..data.size - at || length in 7..11) return null
        if (length > 6) {
            val literal = data[at + 10].toInt() and 255
            val dict = data[at + 11].toInt() and 255
            if (literal !in 0..1 || dict !in 4..6) return null
            if (expected == 18) payload = decodeFinaleDclText(data, at + 10, at + length, MUS_TEXT_LIMIT)
        }
        at += length
    }
    return payload.takeIf { at == data.size }
}

private fun finaleZlibAt(data: ByteArray, at: Int): Boolean {
    if (at !in 0 until data.lastIndex) return false
    val cmf = data[at].toInt() and 255
    val flg = data[at + 1].toInt() and 255
    return cmf and 15 == 8 && cmf ushr 4 <= 7 && flg and 32 == 0 && ((cmf shl 8) + flg) % 31 == 0
}

private fun readFinaleZlibLyricsPool(data: ByteArray): ByteArray? {
    var searches = 0
    var globalBudget = MUS_EXPANDED_LIMIT * 2
    fun inflate(at: Int, limit: Int, keep: Boolean): Pair<Int, ByteArray?>? = runCatching {
        val inflater = Inflater()
        try {
            inflater.setInput(data, at, data.size - at)
            val sink = if (keep) ByteArrayOutputStream() else null
            val scratch = ByteArray(8192)
            var decoded = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(scratch)
                require((n > 0 || inflater.finished()) && n <= limit - decoded && n <= globalBudget)
                decoded += n
                globalBudget -= n
                sink?.write(scratch, 0, n)
            }
            val consumed = inflater.bytesRead
            require(consumed > 0 && consumed <= data.size - at)
            (at + consumed.toInt()) to (sink?.toByteArray() ?: if (decoded >= 4096) ByteArray(1) else null)
        } finally { inflater.end() }
    }.getOrNull()
    for (start in 0xa0 until minOf(data.size - 1, 4096)) {
        if (!finaleZlibAt(data, start)) continue
        if (++searches > 64 || globalBudget <= 0) return null
        val first = inflate(start, MUS_EXPANDED_LIMIT, false) ?: continue
        if (first.second == null) continue
        var next = first.first
        var final: ByteArray? = null
        repeat(3) { idx ->
            if (next >= data.size) return@repeat
            next = when {
                finaleZlibAt(data, next + 10) -> next + 10
                finaleZlibAt(data, next) -> next
                else -> { next = data.size; return@repeat }
            }
            val stream = inflate(next, if (idx == 2) MUS_TEXT_LIMIT else MUS_EXPANDED_LIMIT, idx == 2)
            if (stream == null) { next = data.size; return@repeat }
            next = stream.first
            if (idx == 2) final = stream.second
        }
        if (final != null && readFinaleLyricTags(final, false) != null) return final
    }
    return null
}

private fun readFinaleLyricTags(pool: ByteArray, mac: Boolean): String? {
    // ISO 8859-1 preserves the original byte offsets and excludes accidental UTF-8 matching.
    val bytesAsText = pool.toString(Charsets.ISO_8859_1)
    // Text pool has named literal records, including numbered font/banner blocks.
    if (!bytesAsText.startsWith("^block(") && !bytesAsText.startsWith("^fileInfo(") && !bytesAsText.startsWith("^verse(")) return null
    val output = StringBuilder()
    val ids = hashSetOf<Pair<String, Int>>()
    val unique = hashSetOf<String>()
    var pos = 0
    while (pos < bytesAsText.length) {
        val record = musLyricRecord.find(bytesAsText, pos) ?: break
        val start = record.range.last + 1
        val end = bytesAsText.indexOf("^end", start)
        if (end < 0) return null
        pos = end + 4
        val id = record.groupValues[2].toIntOrNull()?.takeIf { it in 1..32767 } ?: continue
        if (!ids.add(record.groupValues[1] to id)) continue
        if (ids.size > 4096 || end - start > MUS_LYRIC_LIMIT) return null
        val literal = ByteArrayOutputStream()
        var at = start
        while (at < end) {
            val b = pool[at++].toInt() and 255
            // Binary Enigma formatting: caret, one high-byte opcode, four bytes.
            if (b == 94 && at + 5 <= end && pool[at].toInt() and 255 >= 128) {
                val first = pool[at].toInt() and 255
                val second = pool[at + 1].toInt() and 255
                at += if (first == 0xc2 && second in 0x80..0xbf && at + 6 <= end) 6 else 5
            } else literal.write(b)
        }
        val raw = literal.toByteArray()
        val lyric = runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString()
        }.getOrElse { raw.toString(Charset.forName(if (mac) "x-MacRoman" else "windows-1252")) }
        val lines = lyric.replace(musTextCommand, "").replace("\r\n", "\n").replace('\r', '\n')
            .lineSequence().map { it.trim() }
            .filter { line -> line.isNotEmpty() && line.none { it.code < 32 && it != '\t' || it.code == 127 } }
            .joinToString("\n")
        if (lines.isNotEmpty() && unique.add(lines)) {
            if (output.length + lines.length + 1 > MUS_LYRIC_LIMIT) return null
            if (output.isNotEmpty()) output.append('\n')
            output.append(lines)
        }
    }
    return output.toString().takeIf(String::isNotBlank)
}
