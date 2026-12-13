package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExtremeKaraokeLyricsTest {
    @Test fun nativeDirectorySelectsOnlyThaiLyricsAndPreservesUntimedText() {
        val lyricBytes = "Title\r\nArtist\r\nAm\r\n\r\n".toByteArray() +
            byteArrayOf(0xCA.toByte(), 0xC7.toByte(), 0xD1.toByte(), 0xCA.toByte(), 0xB4.toByte(), 0xD5.toByte())
        val compressed = ByteArrayOutputStream().also { output ->
            DeflaterOutputStream(output).use { it.write(lyricBytes) }
        }.toByteArray()
        val directoryStart = 50 + compressed.size
        val directory = ByteArrayOutputStream().also { block ->
            fun number(x: Int) {
                block.write(3)
                block.write(x and 255); block.write(x ushr 8)
            }
            block.write(byteArrayOf(83, 70, 68, 83, 6, 10))
            block.write("LYRIC_DATA".toByteArray())
            number(lyricBytes.size)
            block.write(byteArrayOf(2, 0))
            number(50); number(directoryStart)
            block.write(byteArrayOf(2, 1, 2, 0))
            block.write(ByteArray(16))
            block.write(byteArrayOf(6, 0, 2, 0))
        }.toByteArray()
        val source = ByteBuffer.allocate(directoryStart + directory.size).order(ByteOrder.LITTLE_ENDIAN)
        source.put(".SFDS".toByteArray())
        source.position(0x22)
        source.putLong(directoryStart.toLong()).putLong(source.capacity().toLong())
        source.put(compressed).put(directory)
        assertEquals("สวัสดี", decodeExtremeKaraokeLyrics(source.array()))
        val key = byteArrayOf(0xAF.toByte(), 0xF2.toByte(), 0x4C, 0x9C.toByte(), 0xE9.toByte(),
            0xEA.toByte(), 0x99.toByte(), 0x43)
        val masked = ByteArray(source.capacity()) { (source.get(it).toInt() xor key[it % key.size].toInt()).toByte() }
        assertEquals("สวัสดี", decodeExtremeKaraokeLyrics(masked))
        assertNull(decodeExtremeKaraokeLyrics(masked.copyOf(masked.size - 1)))
        assertNull(decodeExtremeKaraokeLyrics(source.array().clone().also { it[51] = 0 }))
        assertNull(decodeExtremeKaraokeLyrics(source.array().clone().also { it[0x2A] = 0 }))
    }
}
