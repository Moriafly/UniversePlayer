package com.moriafly.universeplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtobufLyricsTest {
    @Test fun spotifyWireKeepsLineAndSyllableOnsets() {
        val word = "雨が降る"
        val first = integer(1, 1500) + string(2, word) +
            message(3, integer(1, 1500) + integer(2, 2)) +
            message(3, integer(1, 1760) + integer(2, 2))
        val second = integer(1, 3150) + string(2, "静かな夜")
        val bytes = envelope(integer(1, 2) + message(2, first) + message(2, second) +
            string(3, "fixture-provider") + string(5, "Fixture provider"))
        assertTrue(isSpotifyLyricsProtobuf(bytes))
        val parsed = decodeProtobufLyrics(bytes).orEmpty()
        assertTrue(parsed.contains("<p begin=\"1500ms\"><span begin=\"1500ms\">雨が</span><span begin=\"1760ms\">降る</span></p>"))
        assertTrue(parsed.contains("<p begin=\"3150ms\">静かな夜</p>"))
    }

    @Test fun zeroModeDoesNotMakeUpTimestamps() {
        val lyrics = message(2, string(2, "Just words")) + message(2, string(2, "Second line")) +
            string(3, "fixture-provider")
        assertEquals("Just words\nSecond line", decodeProtobufLyrics(envelope(lyrics)))
    }

    @Test fun doesNotGuessTextFromUnknownWireOrDamagedRecords() {
        val titleAndBody = message(1, string(1, "Document") + string(2, "some plain prose"))
        assertFalse(isSpotifyLyricsProtobuf(titleAndBody))
        val noProvider = envelope(integer(1, 1) + message(2, integer(1, 2) + string(2, "Hello")))
        assertNull(decodeProtobufLyrics(noProvider))
        val proper = envelope(integer(1, 1) + message(2, integer(1, 2) + string(2, "Hello")) +
            string(3, "fixture-provider"))
        assertNull(decodeProtobufLyrics(proper.copyOf(proper.size - 1)))
        assertNull(decodeProtobufLyrics(proper + byteArrayOf(0x80.toByte(), 0)))
        assertNull(decodeProtobufLyrics(ByteArray(1_048_577)))
        val invalidUtf8 = envelope(message(2, message(2, byteArrayOf(0xc0.toByte(), 0x80.toByte()))) +
            string(3, "fixture-provider"))
        assertNull(decodeProtobufLyrics(invalidUtf8))
    }

    private fun envelope(body: ByteArray) =
        message(1, body) + message(2, integer(1, -12682124L) + integer(2, 12)) + integer(3, 0)

    private fun integer(field: Int, value: Long) = varInt((field shl 3).toLong()) + varInt(value)
    private fun string(field: Int, value: String) = message(field, value.encodeToByteArray())
    private fun message(field: Int, value: ByteArray) =
        varInt((field shl 3 or 2).toLong()) + varInt(value.size.toLong()) + value

    private fun varInt(number: Long): ByteArray {
        var left = number
        val bytes = ArrayList<Byte>()
        do {
            val group = left.toInt() and 127
            left = left ushr 7
            bytes.add((group or if (left != 0L) 128 else 0).toByte())
        } while (left != 0L)
        return bytes.toByteArray()
    }
}
