package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OvertureScoreLyricsTest {
    @Test fun readsOvertureThreeLyricsChunkAndIgnoresTrackMetadata() {
        val lyric = payload {
            writeInt(0); writeShort(1)
            writeInt(0); writeByte(0); writeByte(0); writeByte(0)
            writeByte(0); writeShort(0); writeShort(0)
            val text = "First verse".toByteArray()
            writeShort(text.size); write(ByteArray(38)); write(text); write(ByteArray(10))
        }
        val score = payload { chunk("OVSC", byteArrayOf(3)); chunk("TITL", "Not lyric".toByteArray()); chunk("LYRC", lyric) }
        assertEquals("First verse", decodeOvertureScoreLyrics(score))
        assertNull(decodeOvertureScoreLyrics(score.copyOf(score.size - 1)))
    }

    @Test fun extractsVersionFourExplicitLyricTrackRecords() {
        val measure = payload {
            writeShort(2)
            for (text in listOf("Hal-", "lelujah")) {
                writeShort(text.length + 7 + 29); writeByte(0x18)
                write(ByteArray(29)); writeBytes(text)
            }
        }
        val song = payload {
            chunk("OVSC", byteArrayOf(4)); writeBytes("TRKL"); writeShort(1); chunk("TRAK", byteArrayOf())
            writeBytes("BARL"); writeShort(1)
            chunk("MEAS", byteArrayOf()); chunk("COND", byteArrayOf()); chunk("BDAT", measure)
            writeInt(-1); writeInt(0)
        }
        assertEquals("Hallelujah", decodeOvertureScoreLyrics(song))
    }

    private fun payload(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).use(write) }.toByteArray()
    private fun DataOutputStream.chunk(name: String, bytes: ByteArray) {
        writeBytes(name); writeInt(bytes.size); write(bytes)
    }
}
