package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MidiLyricFileTest {
    @Test fun actualTypeOneMidiPreservesUnknownSeparatelyTimedLyricsAndTempoChange() {
        val standard = decode(standardMidi)
        for (extension in listOf("mid", ".midi", "kar")) {
            assertEquals(expected, decodeMidiLyricFile(standard, extension))
        }
        assertNull(decodeMidiLyricFile(decode(noteOnlyMidi), "mid"))
    }

    @Test fun readsBoundedRiffMidiDataAcrossPaddedUnknownChunks() {
        val riffMidi = riff(listOf(chunk("JUNK", byteArrayOf(1, 2, 3)), chunk("data", decode(standardMidi)),
            chunk("LIST", "INFO".encodeToByteArray())))
        assertEquals(expected, decodeMidiLyricFile(riffMidi, "rmi"))
        assertEquals(expected, decodeMidiLyricFile(riffMidi, ".rmid"))
        assertNull(decodeMidiLyricFile(riffMidi, "mid"))
        assertNull(decodeMidiLyricFile(decode(standardMidi), "rmi"))
    }

    @Test fun rejectsUnknownFormDuplicateDataTruncationAndPlainText() {
        val data = chunk("data", decode(standardMidi))
        val valid = riff(listOf(data))
        assertNull(decodeMidiLyricFile(valid.copyOf(valid.size - 1), "rmid"))
        assertNull(decodeMidiLyricFile(valid.copyOf().also { it[8] = 'W'.code.toByte() }, "rmi"))
        assertNull(decodeMidiLyricFile(riff(listOf(data, data)), "rmi"))
        assertNull(decodeMidiLyricFile(riff(listOf(chunk("data", expected.encodeToByteArray()))), "rmi"))
        val badSize = riff(listOf(data)).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(16, -1) }
        assertNull(decodeMidiLyricFile(badSize, "rmi"))
        assertNull(decodeMidiLyricFile(expected.encodeToByteArray(), "midi"))
    }

    private fun chunk(tag: String, data: ByteArray): ByteArray = ByteBuffer
        .allocate(8 + data.size + data.size % 2)
        .order(ByteOrder.LITTLE_ENDIAN).put(tag.encodeToByteArray()).putInt(data.size).put(data).array()

    private fun riff(chunks: List<ByteArray>): ByteArray = ByteArrayOutputStream().apply {
        write("RIFF".encodeToByteArray())
        write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + chunks.sumOf(ByteArray::size)).array())
        write("RMID".encodeToByteArray())
        chunks.forEach(::write)
    }.toByteArray()

    private fun decode(source: String): ByteArray = Base64.getDecoder().decode(source)
    private val expected = "[00:00.500]First line\n[00:01.500]下一行\n"

    // Genuine Mido 1.3.3 Standard MIDI outputs, authored for these tests.
    private val standardMidi = "TVRoZAAAAAYAAQACAeBNVHJrAAAAEwD/UQMHoSCDYP9RAw9CQAD/LwBNVHJrAAAAKwD/AwZWb2NhbHODYP8FCkZpcnN0IGxpbmWDYP8FCeS4i+S4gOihjAD/LwA="
    private val noteOnlyMidi = "TVRoZAAAAAYAAAABAeBNVHJrAAAAGwD/AQpOb3QgbHlyaWNzAJA8QINggDxAAP8vAA=="
}
