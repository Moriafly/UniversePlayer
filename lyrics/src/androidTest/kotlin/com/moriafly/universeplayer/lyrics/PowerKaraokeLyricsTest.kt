package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull

class PowerKaraokeLyricsTest {
    @Test
    fun pk2V16ReadsOnlyLyricRecords() {
        val fixture = fixture()
        val lyrics = decodePowerKaraokeLyrics(fixture, "pk2")
        assertNotNull(lyrics)
        assertTrue(lyrics!!.contains("""<p begin="1500ms" end="2750ms">A你</p>"""))
        assertNull(decodePowerKaraokeLyrics(fixture, "pk3"))
        assertNull(decodePowerKaraokeLyrics(fixture, "pkd"))
        assertNull(decodePowerKaraokeLyrics(fixture.copyOf(85), "pk2"))
        assertNull(decodePowerKaraokeLyrics(fixture.copyOf().apply { this[4] = -1 }, "pk2"))
    }

    private fun fixture(): ByteArray {
        val bytes = ByteBuffer.allocate(8 + 38 + 26 + 38 + 31).order(ByteOrder.LITTLE_ENDIAN)
        fun record(codepoint: Int, seconds: Double?) {
            bytes.putInt(32).put(0).putInt(if (seconds == null) 0 else 1)
            if (seconds != null) bytes.putDouble(seconds).putInt(0)
            bytes.putInt(0).putInt(codepoint).putInt(0).put(0).putInt(3)
        }
        bytes.putInt(16).putInt(3)
        record('A'.code, 1.5)
        record('你'.code, null)
        record('\n'.code, 2.75)
        bytes.put("not lyric: remote / local path".encodeToByteArray())
        return bytes.array()
    }
}
