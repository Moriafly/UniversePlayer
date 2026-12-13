package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CantorProjectLyricsTest {
    @Test fun followsNativeVoiceChainsAndProjectSampleRate() {
        val output = decodeCantorVcpLyrics(project())
        assertTrue(output?.contains("<p begin=\"500ms\" end=\"750ms\">Grüß</p>") == true)
        assertTrue(output?.contains("<p begin=\"1000ms\" end=\"2000ms\">world</p>") == true)
    }

    @Test fun rejectsUnknownBankAndTruncatedOrBrokenVoiceChains() {
        val data = project()
        assertNull(decodeCantorVcpLyrics(data.copyOf(data.size - 1)))
        assertNull(decodeCantorVcpLyrics(data.copyOf().apply { this[16] = 0 }))
        assertNull(decodeCantorVcpLyrics(data.copyOf().apply { this[362_964 + 1668] = 0 }))
        assertNull(decodeCantorVcpLyrics(data.copyOf().apply { this[362_964 + 64] = 0 }))
    }

    private fun project(): ByteArray {
        val b = ByteBuffer.allocate(362_996 + 2 * 1676)
        b.putInt(0, 0x43636E4B)
        b.putInt(8, 0x46424368)
        b.putInt(12, 4)
        b.putInt(16, 0x56434E52)
        b.putInt(20, 1)
        b.order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(160, 4)
        b.putInt(362_884, 48_000)
        var cursor = 362_964
        fun note(start: Float, end: Float, lyric: ByteArray) {
            b.putInt(cursor, 98)
            b.putInt(cursor + 12, 60)
            b.putFloat(cursor + 16, start)
            b.putInt(cursor + 20, 1)
            b.putInt(cursor + 64, 32)
            lyric.forEachIndexed { i, ch -> b.put(cursor + 68 + i, ch) }
            b.putInt(cursor + 1648, 98)
            b.putInt(cursor + 1652, 1)
            b.putInt(cursor + 1656, 1)
            b.putFloat(cursor + 1664, end)
            cursor += 1668
        }
        note(48_000f, 96_000f, "world".encodeToByteArray())
        b.putInt(cursor, 99)
        cursor += 4
        note(24_000f, 36_000f, byteArrayOf(71, 114, 252.toByte(), 223.toByte()))
        repeat(7) { b.putInt(cursor, 99); cursor += 4 }
        return b.array()
    }
}
