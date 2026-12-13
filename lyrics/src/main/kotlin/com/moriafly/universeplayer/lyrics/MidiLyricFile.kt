package com.moriafly.universeplayer.lyrics

import java.util.Locale

private const val MIDI_LYRIC_BYTES = 4 * 1024 * 1024
internal const val MAX_MIDI_LYRIC_FILE_BYTES = MIDI_LYRIC_BYTES + 64 * 1024

/**
 * RIFF RMID embeds one complete Standard MIDI File in its data chunk.
 * This importer uses the existing KAR/SMF lyric events reader, never a synthesizer.
 */
internal fun decodeMidiLyricFile(bytes: ByteArray, extension: String): String? =
    when (extension.lowercase(Locale.ROOT).removePrefix(".")) {
        "mid", "midi", "kar" -> decodeMidiKaraoke(bytes)
        "rmi", "rmid" -> unwrapRiffMidi(bytes)?.let(::decodeMidiKaraoke)
        else -> null
    }

private fun unwrapRiffMidi(bytes: ByteArray): ByteArray? {
    if (bytes.size !in 26..MAX_MIDI_LYRIC_FILE_BYTES ||
        !bytes.midiRiffTag(0, "RIFF") || !bytes.midiRiffTag(8, "RMID")) return null
    val formLength = bytes.midiRiffU32(4)
    if (formLength < 4 || formLength > bytes.size.toLong() - 8) return null
    val limit = 8 + formLength.toInt()
    // RIFF payloads may have the single outer pad byte, but no unexplained trailing tail.
    if (bytes.size != limit && !(formLength % 2 == 1L && bytes.size == limit + 1 && bytes[limit] == 0.toByte())) {
        return null
    }
    var place = 12
    var chunks = 0
    var midiStart = -1
    var midiEnd = -1
    while (place < limit) {
        if (place > limit - 8 || ++chunks > 1_024) return null
        val size = bytes.midiRiffU32(place + 4)
        val body = place + 8
        val paddedSize = size + (size and 1L)
        if (paddedSize > limit - body) return null
        if (bytes.midiRiffTag(place, "data")) {
            if (midiStart >= 0 || size !in 14L..MIDI_LYRIC_BYTES.toLong() || !bytes.midiRiffTag(body, "MThd")) return null
            midiStart = body
            midiEnd = body + size.toInt()
        }
        place = body + paddedSize.toInt()
    }
    return if (midiStart >= 0) bytes.copyOfRange(midiStart, midiEnd) else null
}

private fun ByteArray.midiRiffTag(offset: Int, value: String): Boolean =
    offset >= 0 && offset <= size - value.length &&
        value.indices.all { (this[offset + it].toInt() and 255) == value[it].code }

private fun ByteArray.midiRiffU32(offset: Int): Long =
    (0..3).fold(0L) { value, i -> value or ((this[offset + i].toLong() and 255) shl (8 * i)) }
