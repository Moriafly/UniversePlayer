package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HosterKmaLyricsTest {
    @Test fun readsTimedCdgFromPrependedKaraokeZip() {
        val cues = decode(wrap())
        assertEquals(1, cues.size)
        assertEquals(1000L, cues.single().startMillis)
        assertEquals(2000L, cues.single().endMillis)
        assertTrue(cues.single().pixels.any { it == -1 })
    }

    @Test fun rejectsBareZipUnpairedAudioAndBrokenDirectory() {
        assertTrue(decode(wrap(prefix = ByteArray(0))).isEmpty())
        assertTrue(decode(wrap(audio = "wrong.mp3")).isEmpty())
        val bytes = wrap()
        assertTrue(decode(bytes.copyOf(bytes.size - 4)).isEmpty())
    }

    private fun decode(bytes: ByteArray): List<BitmapSubtitleCue> {
        val file = File.createTempFile("hoster-fixture", ".kma")
        return try {
            file.writeBytes(bytes)
            hosterKmaLyricCues(file)
        } finally {
            file.delete()
        }
    }

    private fun wrap(prefix: ByteArray = ByteArray(256) { 42 }, audio: String = "karaoke/track.mp3"): ByteArray {
        val stream = ByteArray(650 * 24)
        fun packet(index: Int, op: Int, vararg data: Int) {
            val offset = index * 24
            stream[offset] = 9
            stream[offset + 1] = op.toByte()
            data.forEachIndexed { i, value -> stream[offset + 4 + i] = value.toByte() }
        }
        packet(0, 1)
        packet(1, 30, 0, 0, 63, 63)
        packet(300, 6, 0, 1, 6, 10, *IntArray(12) { 63 })
        packet(600, 1)
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use {
            it.putNextEntry(ZipEntry(audio))
            it.write(byteArrayOf(1, 2, 3)) // Audio is deliberately never decoded.
            it.closeEntry()
            it.putNextEntry(ZipEntry("karaoke/Track.cdg"))
            it.write(stream)
            it.closeEntry()
        }
        return prefix + zip.toByteArray()
    }
}
