package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.roundToLong

// VirSyn CANTOR 2's version-4 VCNR bank. Layout verified against the vendor's
// bundled CANTOR 2.5 demo projects; this is not a generic FXB or older version reader.
private const val CANTOR_TRACKS_OFFSET = 362_964
private const val CANTOR_TRACKS = 8
private const val CANTOR_NOTE_BYTES = 1668
private const val CANTOR_MIN_BYTES = CANTOR_TRACKS_OFFSET + CANTOR_TRACKS * 4
internal const val MAX_CANTOR_PROJECT_BYTES = 16 * 1024 * 1024

internal fun decodeCantorVcpLyrics(bytes: ByteArray): String? {
    if (bytes.size !in CANTOR_MIN_BYTES..MAX_CANTOR_PROJECT_BYTES) return null
    val header = ByteBuffer.wrap(bytes)
    if (header.getInt(0) != 0x43636E4B || header.getInt(8) != 0x46424368 ||
        header.getInt(12) != 4 || header.getInt(16) != 0x56434E52 || header.getInt(20) != 1
    ) return null
    val input = header.order(ByteOrder.LITTLE_ENDIAN)
    if (input.getInt(160) != 4) return null
    val sampleRate = input.getInt(362_884)
    if (sampleRate !in 8_000..384_000 || (bytes.size - CANTOR_MIN_BYTES) % (CANTOR_NOTE_BYTES + 8) != 0) return null
    val expectedNotes = (bytes.size - CANTOR_MIN_BYTES) / (CANTOR_NOTE_BYTES + 8)
    val cues = ArrayList<LyricLine>(expectedNotes)
    var cursor = CANTOR_TRACKS_OFFSET
    var count = 0
    repeat(CANTOR_TRACKS) {
        while (true) {
            if (cursor > bytes.size - 4) return null
            val event = input.getInt(cursor)
            if (event == 99) {
                cursor += 4
                break
            }
            if (event != 98 || cursor > bytes.size - CANTOR_NOTE_BYTES || ++count > expectedNotes ||
                input.getInt(cursor + 4) != 0 || input.getInt(cursor + 12) !in 0..127 ||
                input.getInt(cursor + 64) != 32 || input.getInt(cursor + 1648) != 98 ||
                input.getInt(cursor + 1652) != 1
            ) return null

            // Positions are floating-point sample offsets at the rate saved in the project.
            val begin = input.getFloat(cursor + 16).toDouble()
            val end = input.getFloat(cursor + 1664).toDouble()
            if (!begin.isFinite() || !end.isFinite() || begin < 0.0 || end <= begin ||
                end > sampleRate.toDouble() * 86_400.0
            ) return null
            val lyric = cantorText(bytes, cursor + 68) ?: return null
            if (lyric.isNotBlank()) {
                val startMillis = (begin * 1000.0 / sampleRate).roundToLong()
                val endMillis = (end * 1000.0 / sampleRate).roundToLong()
                cues += LyricLine(startMillis, lyric, endMillis = endMillis.takeIf { it > startMillis })
            }
            cursor += CANTOR_NOTE_BYTES
        }
    }
    // A separate eight-byte score-editing entry is present for every note.
    if (count != expectedNotes || bytes.size - cursor != count * 8) return null
    return karaokeImportSource(cues.sortedBy(LyricLine::timeMillis))
}

private fun cantorText(bytes: ByteArray, offset: Int): String? {
    var end = offset
    while (end < offset + 32 && bytes[end] != 0.toByte()) end++
    if (end == offset) return ""
    val utf8 = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, end - offset)).toString()
    } catch (_: CharacterCodingException) {
        String(bytes, offset, end - offset, Charset.forName("windows-1252"))
    }
    val text = utf8.trim()
    return text.takeUnless { it.any { ch -> ch.isISOControl() || ch == '\uFFFD' } }
}
