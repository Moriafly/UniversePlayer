package com.moriafly.universeplayer.lyrics

// SMF and Lyric Meta Event: https://midi.org/standard-midi-files
// Soft Karaoke text conventions: https://www.mixagesoftware.com/en/midikit/help/HTML/karaoke_formats.html
fun hasMidiKaraokeHeader(bytes: ByteArray): Boolean =
    bytes.size >= 14 && bytes[0] == 77.toByte() && bytes[1] == 84.toByte() &&
        bytes[2] == 104.toByte() && bytes[3] == 100.toByte()

/** Extract synchronized lyric lines from Standard MIDI File type 0/1, without synthesizing audio. */
fun decodeMidiKaraoke(bytes: ByteArray): String? {
    if (bytes.size > 4 * 1024 * 1024 || !hasMidiKaraokeHeader(bytes)) return null
    return try {
        parseMidiKaraoke(bytes)
    } catch (_: InvalidKaraokeMidi) {
        null
    }
}

private class InvalidKaraokeMidi : RuntimeException()

private class KaraokeMidiCursor(val bytes: ByteArray, var i: Int = 0, val end: Int = bytes.size) {
    fun byte(): Int {
        if (i >= end) throw InvalidKaraokeMidi()
        return bytes[i++].toInt() and 255
    }
    fun word(): Int = (byte() shl 8) or byte()
    fun int(): Int = (word() shl 16) or word()
    fun vlq(): Int {
        var value = 0
        repeat(4) {
            val part = byte()
            value = (value shl 7) or (part and 127)
            if (part < 128) return value
        }
        throw InvalidKaraokeMidi()
    }
    fun take(length: Int): KaraokeMidiCursor {
        if (length < 0 || length > end - i) throw InvalidKaraokeMidi()
        val part = KaraokeMidiCursor(bytes, i, i + length)
        i += length
        return part
    }
}

private data class KaraokeMidiText(val tick: Long, val value: String)
private data class KaraokeMidiTempo(val tick: Long, val microsPerQuarter: Int)

private fun parseMidiKaraoke(bytes: ByteArray): String? {
    val file = KaraokeMidiCursor(bytes)
    file.int()
    val header = file.take(file.int())
    val format = header.word()
    val count = header.word()
    val division = header.word()
    if (format !in 0..1 || count !in 1..256 || format == 0 && count != 1 || division == 0) return null
    val tempo = mutableListOf(KaraokeMidiTempo(0, 500_000))
    val softText = mutableListOf<List<KaraokeMidiText>>()
    val standardText = mutableListOf<List<KaraokeMidiText>>()
    var softHeader = false
    var remainingText = 100_000
    repeat(count) {
        var trackId = file.int()
        var track = file.take(file.int())
        while (trackId != 0x4d54726b) {
            trackId = file.int()
            track = file.take(file.int())
        }
        val texts = mutableListOf<KaraokeMidiText>()
        val lyrics = mutableListOf<KaraokeMidiText>()
        var tick = 0L
        var running = 0
        while (track.i < track.end) {
            tick += track.vlq()
            var status = track.byte()
            if (status < 128) {
                if (running == 0) throw InvalidKaraokeMidi()
                track.i--
                status = running
            }
            when (status) {
                in 0x80..0xef -> {
                    running = status
                    repeat(if ((status and 0xe0) == 0xc0) 1 else 2) {
                        if (track.byte() >= 128) throw InvalidKaraokeMidi()
                    }
                }
                0xf0, 0xf7 -> {
                    running = 0
                    track.take(track.vlq())
                }
                0xff -> {
                    running = 0
                    val kind = track.byte()
                    val payload = track.take(track.vlq())
                    if (kind == 0x2f) break
                    if (kind == 0x51 && payload.end - payload.i == 3) {
                        val rate = (payload.byte() shl 16) or payload.word()
                        if (rate > 0) {
                            if (tempo.size >= 100_000) throw InvalidKaraokeMidi()
                            tempo.add(KaraokeMidiTempo(tick, rate))
                        }
                    }
                    if (kind == 1 || kind == 5) {
                        val length = payload.end - payload.i
                        if (length == 0) continue
                        if (length > 8192 || remainingText-- <= 0) throw InvalidKaraokeMidi()
                        val data = bytes.copyOfRange(payload.i, payload.end)
                        val value = try {
                            data.decodeToString(throwOnInvalidSequence = true)
                        } catch (_: java.nio.charset.CharacterCodingException) {
                            String(data, Charsets.ISO_8859_1)
                        }.trimEnd('\u0000')
                        if (value.equals("@KMIDI KARAOKE FILE", ignoreCase = true)) softHeader = true
                        if (value.startsWith('@')) continue
                        if (kind == 1) texts.add(KaraokeMidiText(tick, value))
                        else lyrics.add(KaraokeMidiText(tick, value))
                    }
                }
                else -> throw InvalidKaraokeMidi()
            }
        }
        softText.add(texts)
        standardText.add(lyrics)
    }
    val standard = standardText.maxByOrNull { it.size }.orEmpty()
    val soft = softText.filter { softHeader || it.count { e -> e.value.startsWith('/') || e.value.startsWith('\\') } >= 2 }
        .maxByOrNull { it.size }.orEmpty()
    val events = if (softHeader && soft.isNotEmpty() || standard.isEmpty()) soft else standard
    if (events.isEmpty()) return null
    val isSoft = events === soft
    val changes = tempo.sortedBy { it.tick }
    var tempoIndex = 0
    var lastTick = 0L
    var elapsedMicros = 0.0
    fun millis(tick: Long): Long {
        if (division >= 0x8000) {
            val framesCode = 256 - (division shr 8)
            val frames = when (framesCode) {
                24, 25, 30 -> framesCode.toDouble()
                29 -> 30_000.0 / 1001
                else -> throw InvalidKaraokeMidi()
            }
            if ((division and 255) == 0) throw InvalidKaraokeMidi()
            return (tick * 1000.0 / (frames * (division and 255))).toLong()
        }
        while (tempoIndex + 1 < changes.size && changes[tempoIndex + 1].tick <= tick) {
            val change = changes[tempoIndex + 1]
            elapsedMicros += (change.tick - lastTick).toDouble() * changes[tempoIndex].microsPerQuarter / division
            lastTick = change.tick
            tempoIndex++
        }
        return ((elapsedMicros + (tick - lastTick).toDouble() * changes[tempoIndex].microsPerQuarter / division) / 1000).toLong()
    }
    val out = StringBuilder()
    val line = StringBuilder()
    var lineStart = 0L
    val hasBreaks = events.any { '\r' in it.value || '\n' in it.value }
    fun flush() {
        if (line.isNotBlank()) appendKaraokeLrcLine(out, lineStart, line.toString().trim())
        line.clear()
    }
    for ((tick, value) in events) {
        val time = millis(tick)
        if (time > 86_400_000) throw InvalidKaraokeMidi()
        for (char in value) {
            if (char == '\r' || char == '\n' || isSoft && (char == '/' || char == '\\')) {
                flush()
            } else if (!char.isISOControl()) {
                if (line.isEmpty()) lineStart = time
                line.append(char)
            }
        }
        if (!isSoft && !hasBreaks) flush()
    }
    flush()
    return out.toString().takeIf { it.isNotBlank() }
}

internal fun appendKaraokeLrcLine(out: StringBuilder, ms: Long, text: String) {
    val minutes = (ms / 60_000).toString().padStart(2, '0')
    val seconds = (ms / 1000 % 60).toString().padStart(2, '0')
    val fraction = (ms % 1000).toString().padStart(3, '0')
    out.append('[').append(minutes).append(':').append(seconds).append('.').append(fraction)
        .append(']').append(text).append('\n')
}
