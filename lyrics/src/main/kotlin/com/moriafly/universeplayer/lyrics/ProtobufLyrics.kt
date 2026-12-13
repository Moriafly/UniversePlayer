package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

// Spotify ColorLyrics v2 wire schema, independently documented here:
// https://github.com/mIwr/SwiftySpot/blob/3c27861756af786cde610298e3e5fec6fbdf0e80/Proto/Lyrics.proto
// https://github.com/tomakino/LyricProvider/blob/96a29cbe680351d134a5364037a7d975854acb34/docs/spotify-lyrics-proto.md
internal fun decodeProtobufLyrics(bytes: ByteArray): String? =
    parseSpotifyLyricsEnvelope(bytes)?.let(::karaokeImportSource)

/** A schema-checked probe for .bin, never a generic protobuf or readable-string heuristic. */
internal fun isSpotifyLyricsProtobuf(bytes: ByteArray): Boolean = parseSpotifyLyricsEnvelope(bytes) != null

private const val protoBytesLimit = 1_048_576
private const val protoLineLimit = 10_000
private const val protoClockLimit = 86_400_000L
private class InvalidLyricsWire : RuntimeException()
private fun wireCheck(valid: Boolean) { if (!valid) throw InvalidLyricsWire() }

private class LyricsWire(
    private val bytes: ByteArray,
    private var pos: Int = 0,
    private val end: Int = bytes.size,
) {
    val remaining: Int get() = end - pos
    fun varint(): Long {
        var result = 0L
        repeat(10) { i ->
            wireCheck(pos < end)
            val value = bytes[pos++].toInt() and 255
            if (i == 9) wireCheck(value <= 1)
            result = result or ((value and 127).toLong() shl (i * 7))
            if (value < 128) {
                wireCheck(i == 0 || value > 0) // canonical integer, including 10-byte int64.
                return result
            }
        }
        throw InvalidLyricsWire()
    }
    fun key(): Pair<Int, Int> {
        val value = varint()
        wireCheck(value in 8..0xffffffffL)
        val wire = (value and 7).toInt()
        wireCheck(wire in listOf(0, 1, 2, 5)) // Deprecated groups are not part of this schema.
        return (value ushr 3).toInt() to wire
    }
    private fun length(): Int {
        val length = varint()
        wireCheck(length in 0L..remaining.toLong())
        return length.toInt()
    }
    private fun advance(count: Int): Int {
        wireCheck(count in 0..remaining)
        val start = pos
        pos += count
        return start
    }
    fun message(): LyricsWire {
        val count = length()
        val start = advance(count)
        return LyricsWire(bytes, start, start + count)
    }
    fun string(maxBytes: Int): String {
        val count = length()
        wireCheck(count <= maxBytes)
        val start = advance(count)
        val value = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, start, count)).toString()
        wireCheck(value.none { it.isISOControl() && it !in "\t\n\r" })
        return value
    }
    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> advance(8)
            2 -> advance(length())
            5 -> advance(4)
            else -> throw InvalidLyricsWire()
        }
    }
}

private fun parseSpotifyLyricsEnvelope(bytes: ByteArray): List<LyricLine>? {
    if (bytes.size !in 5..protoBytesLimit) return null
    return try {
        val envelope = LyricsWire(bytes)
        var lyrics: List<LyricLine>? = null
        var fields = 0
        while (envelope.remaining > 0) {
            wireCheck(++fields <= 512)
            val (number, wire) = envelope.key()
            when (number) {
                1 -> {
                    wireCheck(wire == 2 && lyrics == null)
                    lyrics = readSpotifyLineMessage(envelope.message())
                }
                2, 4 -> {
                    wireCheck(wire == 2)
                    val colors = envelope.message()
                    var count = 0
                    while (colors.remaining > 0) {
                        wireCheck(++count <= 32)
                        val (field, colorWire) = colors.key()
                        if (field in 1..3) wireCheck(colorWire == 0)
                        colors.skip(colorWire)
                    }
                }
                3 -> {
                    wireCheck(wire == 0 && envelope.varint() in 0..1)
                }
                else -> envelope.skip(wire)
            }
        }
        lyrics
    } catch (_: InvalidLyricsWire) {
        null
    } catch (_: CharacterCodingException) {
        null
    }
}

private val providerPattern = Regex("[A-Za-z0-9][A-Za-z0-9 _.-]{0,127}")

private fun readSpotifyLineMessage(message: LyricsWire): List<LyricLine> {
    var syncType: Int? = null
    var provider: String? = null
    val lines = ArrayList<LyricLine>()
    var total = 0
    var fields = 0
    while (message.remaining > 0) {
        wireCheck(++fields <= 20_000)
        val (number, wire) = message.key()
        when (number) {
            1 -> {
                wireCheck(wire == 0 && syncType == null)
                val mode = message.varint()
                wireCheck(mode in 0..2)
                syncType = mode.toInt()
            }
            2 -> {
                wireCheck(wire == 2 && lines.size < protoLineLimit)
                val line = readSpotifyLyricLine(message.message())
                total += line.text.length + 1
                wireCheck(total <= 131_072)
                lines.add(line)
            }
            3 -> {
                wireCheck(wire == 2 && provider == null)
                provider = message.string(128)
            }
            4, 5, 7, 10 -> {
                wireCheck(wire == 2)
                message.string(4096)
            }
            else -> message.skip(wire) // Never interpret optional alternatives as the original lyric.
        }
    }
    wireCheck(!provider.isNullOrBlank() && providerPattern.matches(provider) && lines.any { it.text.isNotBlank() })
    val mode = syncType ?: 0
    if (mode == 0) return lines.map { it.copy(timeMillis = -1, words = emptyList()) }
    wireCheck(lines.zipWithNext().all { (before, after) -> before.timeMillis <= after.timeMillis })
    return if (mode == 2) lines else lines.map { it.copy(words = emptyList()) }
}

private fun readSpotifyLyricLine(line: LyricsWire): LyricLine {
    var start: Long? = null
    var words: String? = null
    val syllables = ArrayList<Pair<Long, Long>>()
    var fields = 0
    while (line.remaining > 0) {
        wireCheck(++fields <= 2048)
        val (field, wire) = line.key()
        when (field) {
            1 -> {
                wireCheck(wire == 0 && start == null)
                start = line.varint()
                wireCheck(start in 0..protoClockLimit)
            }
            2 -> {
                wireCheck(wire == 2 && words == null)
                words = line.string(8192)
            }
            3 -> {
                wireCheck(wire == 2 && syllables.size < 1024)
                syllables.add(readSpotifySyllable(line.message()))
            }
            else -> line.skip(wire)
        }
    }
    val text = words ?: ""
    val onset = start ?: 0L
    var offset = 0
    var last = onset
    val timed = ArrayList<LyricWord>()
    for ((time, count) in syllables) {
        if (time !in last..protoClockLimit || count !in 1L..(text.length - offset).toLong()) {
            timed.clear()
            break
        }
        val end = offset + count.toInt()
        if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
            timed.clear()
            break
        }
        timed.add(LyricWord(time, offset, end))
        last = time
        offset = end
    }
    return LyricLine(onset, text, timed)
}

private fun readSpotifySyllable(syllable: LyricsWire): Pair<Long, Long> {
    var time: Long? = null
    var chars: Long? = null
    var fields = 0
    while (syllable.remaining > 0) {
        wireCheck(++fields <= 32)
        val (field, wire) = syllable.key()
        when (field) {
            1 -> {
                wireCheck(wire == 0 && time == null)
                time = syllable.varint()
            }
            2 -> {
                wireCheck(wire == 0 && chars == null)
                chars = syllable.varint()
            }
            else -> syllable.skip(wire)
        }
    }
    return (time ?: 0L) to (chars ?: 0L)
}
