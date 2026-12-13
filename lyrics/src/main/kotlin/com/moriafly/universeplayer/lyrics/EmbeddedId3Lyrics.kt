package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.IOException
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

data class EmbeddedId3Lyrics(val synchronized: String?, val unsynchronized: String?)

// ID3v2.2/2.3/2.4 frame syntax: https://id3.org/id3v2.4.0-frames
/** Read only a leading ID3 tag or an ID3 container chunk, without decoding audio. */
fun readEmbeddedId3Lyrics(file: File): EmbeddedId3Lyrics? = try {
    FileInputStream(file).use { readEmbeddedId3Lyrics(it.channel) }
} catch (_: IOException) {
    null
}

/** The caller owns the seekable channel and closes it. */
fun readEmbeddedId3Lyrics(input: SeekableByteChannel): EmbeddedId3Lyrics? {
    return try {
        val at = input.id3Location() ?: return null
        input.position(at.offset)
        val header = input.readId3Bytes(10)
        if (!header.magic(0, "ID3")) return null
        val size = header.be(6, 4, syncSafe = true)
        if (size !in 1..2_097_152 || size.toLong() > at.length - 10 || size > input.size() - input.position()) return null
        val bytes = input.readId3Bytes(size)
        readId3Tag(header, bytes)
    } catch (_: IOException) {
        null
    } catch (_: InvalidId3Lyrics) {
        null
    }
}

/** Interpret an explicit ID3 packet (e.g. timed ID3 metadata in MPEG-TS), not raw media bytes. */
internal fun readId3LyricPacket(data: ByteArray): EmbeddedId3Lyrics? = try {
    if (!data.magic(0, "ID3") || data.size !in 11..16_384) null else {
        val size = data.be(6, 4, syncSafe = true)
        if (size !in 1..data.size - 10) null else readId3Tag(data.copyOfRange(0, 10), data.copyOfRange(10, 10 + size))
    }
} catch (_: InvalidId3Lyrics) {
    null
}

private fun SeekableByteChannel.readId3Bytes(size: Int): ByteArray {
    val result = ByteArray(size)
    val target = ByteBuffer.wrap(result)
    while (target.hasRemaining()) if (read(target) <= 0) throw InvalidId3Lyrics()
    return result
}

private data class Id3Location(val offset: Long, val length: Long)
private class InvalidId3Lyrics : RuntimeException()

private fun SeekableByteChannel.id3Location(): Id3Location? {
    if (size() < 10) return null
    position(0)
    val first = readId3Bytes(minOf(size(), 12).toInt())
    if (first.magic(0, "ID3")) return Id3Location(0L, size())
    if (first.size < 12) return null
    val riff = first.magic(0, "RIFF") && first.magic(8, "WAVE")
    if (!riff && !(first.magic(0, "FORM") && (first.magic(8, "AIFF") || first.magic(8, "AIFC")))) return null
    val eof = minOf(size(), 8L + first.unsigned32(4, riff))
    var pos = 12L
    repeat(4096) {
        if (pos > eof - 8) return null
        position(pos)
        val chunk = readId3Bytes(8)
        val size = chunk.unsigned32(4, riff)
        if (size > eof - pos - 8) return null
        if (size >= 10 && (chunk.magic(0, "id3 ") || chunk.magic(0, "ID3 "))) return Id3Location(pos + 8, size)
        pos += 8 + size + (size and 1)
    }
    return null
}

private fun ByteArray.magic(at: Int, str: String): Boolean =
    at >= 0 && at <= size - str.length && str.indices.all { this[at + it].toInt() == str[it].code }

private fun ByteArray.unsigned32(at: Int, littleEndian: Boolean): Long {
    var value = 0L
    repeat(4) { i ->
        val index = if (littleEndian) at + 3 - i else at + i
        value = (value shl 8) or (this[index].toLong() and 255L)
    }
    return value
}

private fun ByteArray.be(at: Int, length: Int, syncSafe: Boolean = false): Int {
    if (at < 0 || at > size - length) throw InvalidId3Lyrics()
    var value = 0
    repeat(length) { i ->
        val byte = this[at + i].toInt() and 255
        if (syncSafe && byte > 127) throw InvalidId3Lyrics()
        value = (value shl if (syncSafe) 7 else 8) or byte
    }
    return value
}

private fun ByteArray.undoId3Unsync(): ByteArray {
    val out = ByteArray(size)
    var n = 0
    var i = 0
    while (i < size) {
        val b = this[i++]
        out[n++] = b
        if (b == (-1).toByte() && i < size && this[i] == 0.toByte()) i++
    }
    return out.copyOf(n)
}

private val lyricFrames = setOf("USLT", "ULT", "SYLT", "SLT", "TXXX", "TXX")

private fun readId3Tag(header: ByteArray, raw: ByteArray): EmbeddedId3Lyrics? {
    val version = header.be(3, 1)
    val flags = header.be(5, 1)
    if (version !in 2..4 || version == 2 && flags and 0x40 != 0) return null
    val fullyUnsynced = flags and 0x80 != 0
    val data = if (version < 4 && fullyUnsynced) raw.undoId3Unsync() else raw
    val headSize = if (version == 2) 6 else 10
    var cursor = when {
        version == 3 && flags and 0x40 != 0 -> {
            val length = data.be(0, 4)
            if (length !in 6..data.size - 4) return null
            length + 4
        }
        version == 4 && flags and 0x40 != 0 -> {
            val length = data.be(0, 4, true)
            if (length !in 6..data.size) return null
            length
        }
        else -> 0
    }
    var synced: String? = null
    var plain: String? = null
    var frameCount = 0
    while (cursor <= data.size - headSize && frameCount++ < 32_768) {
        if (data[cursor] == 0.toByte()) break
        val idLength = if (version == 2) 3 else 4
        val name = String(data, cursor, idLength, Charsets.US_ASCII)
        if (name.any { it !in 'A'..'Z' && it !in '0'..'9' }) break
        val size = data.be(cursor + idLength, if (version == 2) 3 else 4, syncSafe = version == 4)
        val status = if (version == 2) 0 else data.be(cursor + 9, 1)
        val begin = cursor + headSize
        if (size < 0 || size > data.size - begin) break
        cursor = begin + size
        if (size !in 4..1_048_576 || name !in lyricFrames ||
            version == 3 && status and 0xc0 != 0 || version == 4 && status and 0x0c != 0
        ) continue // compressed / encrypted frames are not read.
        var payload = data.copyOfRange(begin, cursor)
        if (version == 4 && (fullyUnsynced || status and 2 != 0)) payload = payload.undoId3Unsync()
        val skip = when (version) {
            3 -> if (status and 0x20 != 0) 1 else 0
            4 -> (if (status and 0x40 != 0) 1 else 0) + (if (status and 1 != 0) 4 else 0)
            else -> 0
        }
        if (payload.size - skip < 4) continue
        try {
            when (name) {
                "USLT", "ULT" -> if (plain == null) plain = parseUslt(payload, skip)
                "TXXX", "TXX" -> if (plain == null) plain = parseLyricTextFrame(payload, skip)
                else -> if (synced == null) synced = parseSylt(payload, skip)
            }
        } catch (_: InvalidId3Lyrics) {
            continue
        }
        if (plain != null && synced != null) break
    }
    return EmbeddedId3Lyrics(synced, plain).takeIf { synced != null || plain != null }
}

private class Id3Text(private val bytes: ByteArray, private val code: Int, var position: Int) {
    private var littleEndian = false
    private val wide = code in 1..2
    init { if (code !in 0..3) throw InvalidId3Lyrics() }

    fun read(terminated: Boolean): String {
        val start = position
        var end = position
        if (terminated) {
            val step = if (wide) 2 else 1
            while (end <= bytes.size - step && !(bytes[end] == 0.toByte() && (!wide || bytes[end + 1] == 0.toByte()))) end += step
            if (end > bytes.size - step) throw InvalidId3Lyrics()
            position = end + step
        } else {
            end = bytes.size
            if (wide && (end - start) % 2 != 0) throw InvalidId3Lyrics()
            position = end
        }
        var first = start
        if (code == 1 && end - first >= 2) {
            val marker = bytes.be(first, 2)
            if (marker == 0xfeff || marker == 0xfffe) {
                littleEndian = marker == 0xfffe
                first += 2
            }
        }
        val charset = when (code) {
            0 -> Charsets.ISO_8859_1
            1 -> if (littleEndian) Charsets.UTF_16LE else Charsets.UTF_16BE
            2 -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        return String(bytes, first, end - first, charset)
    }

    fun stamp(): Long = bytes.unsigned32(position, false).also {
        position += 4
    }
}

private fun parseUslt(payload: ByteArray, offset: Int): String? {
    val reader = Id3Text(payload, payload.be(offset, 1), offset + 4)
    reader.read(true)
    return reader.read(false).trim('\u0000', '\uFEFF', ' ', '\n', '\r', '\t').takeIf { it.isNotBlank() && '\u0000' !in it }
}

private val userLyricKeys = setOf("LYRICS", "UNSYNCEDLYRICS", "UNSYNCHRONIZEDLYRICS", "SYNCEDLYRICS", "SYNCHRONIZEDLYRICS")

private fun parseLyricTextFrame(payload: ByteArray, offset: Int): String? {
    val reader = Id3Text(payload, payload.be(offset, 1), offset + 1)
    if (reader.read(true).uppercase() !in userLyricKeys) return null
    return reader.read(false).trim('\u0000', '\uFEFF', ' ', '\n', '\r', '\t').takeIf { it.isNotBlank() && '\u0000' !in it }
}

private fun parseSylt(payload: ByteArray, offset: Int): String? {
    if (payload.size - offset < 8 || payload.be(offset + 4, 1) != 2 ||
        payload.be(offset + 5, 1) !in 0..1
    ) return null // Only millisecond lyrics, not MPEG-frame timestamps or spoken/non-lyric tags.
    val reader = Id3Text(payload, payload.be(offset, 1), offset + 6)
    reader.read(true)
    val events = ArrayList<Pair<Long, String>>()
    var previous = -1L
    while (reader.position < payload.size) {
        if (events.size >= 30_000) return null
        val text = reader.read(true)
        if (reader.position > payload.size - 4) return null
        val time = reader.stamp()
        if (time < previous || time > 86_400_000) return null
        events.add(time to text)
        previous = time
    }
    val grouped = events.any { (_, text) -> '\n' in text || '\r' in text }
    val lines = ArrayList<LyricLine>()
    val text = StringBuilder()
    val words = ArrayList<LyricWord>()
    fun finish() {
        if (words.isNotEmpty() && text.isNotBlank()) lines.add(LyricLine(words.first().timeMillis, text.toString(), words.toList()))
        text.clear()
        words.clear()
    }
    for ((time, value) in events) {
        val fragments = value.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for ((index, part) in fragments.withIndex()) {
            if (index > 0) finish()
            if (part.isEmpty()) continue
            val start = text.length
            text.append(part)
            if (part.isNotBlank()) words.add(LyricWord(time, start, text.length))
        }
        if (!grouped) finish()
    }
    finish()
    return karaokeImportSource(lines)
}
