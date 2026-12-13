package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.InflaterInputStream

private const val MAX_NOTE_WORTHY = 8 * 1024 * 1024
private val nwcMagic = "[NoteWorthy ArtWare]\u0000\u0000\u0000[NoteWorthy Composer]\u0000".toByteArray()
private val nwzMagic = "[NWZ]\u0000".toByteArray()
private val nwcVersions = setOf(0x011E, 0x0132, 0x0137, 0x0146, 0x014B, 0x0200, 0x0201, 0x0202, 0x0205, 0x024B)

/** Raw NWC or NWZ zlib wrapper. Old versions stop at first staff's explicit lyric fields. */
internal fun decodeNoteWorthyBinaryScoreLyrics(bytes: ByteArray): String? = runCatching {
    require(bytes.size in 8..MAX_NOTE_WORTHY)
    val raw = if (bytes.matchesAt(0, nwzMagic)) {
        val out = ByteArrayOutputStream()
        InflaterInputStream(ByteArrayInputStream(bytes, nwzMagic.size, bytes.size - nwzMagic.size)).use { input ->
            val block = ByteArray(8192)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                require(out.size() + n <= MAX_NOTE_WORTHY)
                out.write(block, 0, n)
            }
        }
        out.toByteArray()
    } else bytes
    require(raw.matchesAt(0, nwcMagic))
    val reader = NoteWorthyCursor(raw, nwcMagic.size)
    // 2.0's version has a zero low byte, while some files have extra zero padding.
    var version = reader.peekWord()
    repeat(16) {
        if (version !in nwcVersions && reader.peek() == 0) {
            reader.skip(1)
            version = reader.peekWord()
        }
    }
    require(version in nwcVersions)
    reader.skip(2)
    reader.skip(1)
    val modern = version >= 0x0200
    repeat(2) { reader.zeroPadding(); reader.skipString() }
    if (modern) reader.skip(8) else reader.zeroPadding()
    reader.skip(2)
    if (version == 0x024B) {
        val begin = "!NoteWorthyComposer(".toByteArray()
        val end = "!NoteWorthyComposer-End".toByteArray()
        val first = reader.position
        require(raw.matchesAt(first, begin))
        for (i in first + begin.size until raw.size) {
            if (raw[i - 1] == '\n'.code.toByte() && raw.matchesAt(i, end)) {
                val stop = i + end.size
                require(stop == raw.size || raw[stop].toInt() in setOf(0, 10, 13))
                return readNoteWorthyText(raw.copyOfRange(first, stop))
            }
        }
        return null
    }
    repeat(if (modern) 6 else 5) { reader.skipString() }
    reader.skip(11)
    repeat(4) { reader.skipMargin() }
    reader.skip(3)
    if (version > 0x011E) reader.skip(33)
    if (modern && !(reader.peekWord() in 4..72 && reader.peek(2) in 32..126)) reader.skipString()
    reader.skip(2)
    fun skipFont() { reader.skipString(); reader.skip(4) }
    val fonts = when {
        version == 0x011E -> 0
        version <= 0x0146 -> 10
        else -> 12
    }
    repeat(fonts) { skipFont() }
    if (version == 0x0146 && reader.peek() !in setOf(0, 255)) repeat(2) { skipFont() }
    reader.skip(4)
    if (version >= 0x0205) reader.skip(14)
    else if (modern && (reader.peekWord() !in 1..256 || reader.peekWord(1) in 1..256)) reader.skip(1)
    require(reader.word() in 1..256)
    val columns = if (version >= 0x0205) 5 else if (modern) 4 else 2
    repeat(columns) { reader.skipString() }
    // Staff header fields through color/alignment, with exact version additions.
    val layout =
        12 + (if (version >= 0x0137) 1 else 0) + (if (modern) 8 else 0) +
            6 + (if (version >= 0x014B) 1 else 0) + 2 + (if (version >= 0x0132) 2 else 0) + 4 +
            (if (version <= 0x0137) 2 else 3)
    reader.skip(layout)
    val verses = reader.word()
    require(verses in 1..8)
    if (version >= 0x0132) reader.skip(4)
    val lines = ArrayList<String>()
    repeat(verses) {
        val storage = reader.word()
        if (storage == 0) return@repeat
        require(storage in 3..32_767)
        val declared = reader.word()
        require(declared <= storage)
        val block = reader.take(storage)
        val lyric = NoteWorthyCursor(block, 2)
        val text = StringBuilder()
        var join = false
        var remaining = 32768
        while (true) {
            require(--remaining >= 0)
            val syllable = lyric.readString()
            if (syllable.isEmpty()) break
            require(syllable.all { it == '\t' || it == '\n' || it == '\r' || it >= ' ' })
            val body = syllable.replace("\r\n", "\n").replace('\r', '\n')
            val leadingJoin = body.startsWith('-') && body.getOrNull(1)?.isLetter() == true
            if (text.isNotEmpty() && !join && !leadingJoin && !text.last().isWhitespace() && !body.first().isWhitespace()) text.append(' ')
            join = body.endsWith('-') && body.length > 1
            val withoutPrefix = if (leadingJoin) body.drop(1) else body
            text.append(if (join) withoutPrefix.dropLast(1) else withoutPrefix)
        }
        val line = text.toString().trim()
        if (line.any { it.isLetterOrDigit() }) lines += line
    }
    lines.distinct().joinToString("\n").takeIf { it.isNotBlank() }
}.getOrNull()

private fun ByteArray.matchesAt(index: Int, pattern: ByteArray): Boolean =
    index in 0..size - pattern.size && pattern.indices.all { this[index + it] == pattern[it] }

private class NoteWorthyCursor(private val bytes: ByteArray, var position: Int) {
    fun peek(ahead: Int = 0): Int = bytes.getOrNull(position + ahead)?.toInt()?.and(255) ?: -1
    fun peekWord(ahead: Int = 0): Int = peek(ahead) or (peek(ahead + 1) shl 8)
    fun word(): Int = peekWord().also { require(it >= 0); skip(2) }
    fun skip(count: Int) { require(count in 0..bytes.size - position); position += count }
    fun take(count: Int): ByteArray { val start = position; skip(count); return bytes.copyOfRange(start, position) }
    fun zeroPadding() {
        var n = 0
        while (peek() == 0) { require(n++ < 64); skip(1) }
    }
    fun skipString() { stringEnd(false) }
    fun skipMargin() { stringEnd(true) }
    fun readString(): String {
        val start = position
        val end = stringEnd(false)
        val data = bytes.copyOfRange(start, end)
        return runCatching { data.decodeToString(throwOnInvalidSequence = true) }
            .getOrElse { data.toString(Charset.forName("windows-1252")) }
    }
    private fun stringEnd(spaced: Boolean): Int {
        val limit = position + 65536
        while (position < limit) {
            val value = peek()
            require(value >= 0)
            val end = position++
            if (value == 0 || spaced && value <= 32) return end
        }
        error("Unterminated NoteWorthy record")
    }
}
