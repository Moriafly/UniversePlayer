package com.moriafly.universeplayer.lyrics

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedId3LyricsTest {
    @Test fun parsesNativeUsltAndMillisecondSylt() {
        val unsynced = byteArrayOf(3) + "eng\u0000Full chorus".encodeToByteArray()
        val synced = byteArrayOf(3, 101, 110, 103, 2, 1, 0) +
            token("First ", 1000) + token("line", 1250) + token("\nNext", 3500)
        val file = fixture("mp3")
        try {
            file.writeBytes(tag(frame("USLT", unsynced) + frame("SYLT", synced)) + byteArrayOf(-1, -5))
            val actual = readEmbeddedId3Lyrics(file)!!
            assertEquals("Full chorus", actual.unsynchronized)
            assertTrue(actual.synchronized.orEmpty().contains("<span begin=\"1000ms\">First </span><span begin=\"1250ms\">line</span>"))
            assertTrue(actual.synchronized.orEmpty().contains("<p begin=\"3500ms\">"))
        } finally { file.delete() }
    }

    @Test fun readsId3WaveAndAiffAndRejectsInvalidFrameClock() {
        val unicode = "eng".encodeToByteArray() + "\uFEFF\u0000夜雨".toByteArray(Charsets.UTF_16LE)
        val unknownClock = byteArrayOf(3, 101, 110, 103, 1, 1, 0) + token("not milliseconds", 111)
        val tag = tag(frame("USLT", byteArrayOf(1) + unicode) + frame("SYLT", unknownClock))
        for (riff in listOf(true, false)) {
            val file = fixture(if (riff) "wav" else "aiff")
            try {
                val little = if (riff) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
                val section = (if (riff) "WAVE" else "AIFF").encodeToByteArray() +
                    "JUNK".encodeToByteArray() + integer(1, little) + byteArrayOf(5, 0) +
                    "ID3 ".encodeToByteArray() + integer(tag.size, little) + tag
                file.writeBytes((if (riff) "RIFF" else "FORM").encodeToByteArray() + integer(section.size, little) + section)
                val actual = readEmbeddedId3Lyrics(file)!!
                assertEquals("夜雨", actual.unsynchronized)
                assertNull(actual.synchronized)
                file.writeBytes(file.readBytes().dropLast(1).toByteArray())
                assertNull(readEmbeddedId3Lyrics(file))
            } finally { file.delete() }
        }
    }

    private fun fixture(extension: String) = File.createTempFile("embedded-lyrics", "." + extension)
    private fun integer(n: Int, order: ByteOrder = ByteOrder.BIG_ENDIAN) = ByteBuffer.allocate(4).order(order).putInt(n).array()
    private fun token(value: String, clock: Int) = (value + "\u0000").encodeToByteArray() + integer(clock)
    private fun sync(n: Int) = byteArrayOf((n shr 21 and 127).toByte(), (n shr 14 and 127).toByte(), (n shr 7 and 127).toByte(), (n and 127).toByte())
    private fun frame(name: String, body: ByteArray) = name.encodeToByteArray() + sync(body.size) + byteArrayOf(0, 0) + body
    private fun tag(body: ByteArray) = "ID3".encodeToByteArray() + byteArrayOf(4, 0, 0) + sync(body.size) + body
}
