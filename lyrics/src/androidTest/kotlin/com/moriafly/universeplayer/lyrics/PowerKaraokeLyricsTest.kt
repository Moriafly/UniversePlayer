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

    @Test
    fun legacyVariantsIgnoreGraphicsEvents() {
        for ((version, extension) in listOf(8 to "pkd", 11 to "pk2")) {
            val bytes = ByteBuffer.allocate(1400).order(ByteOrder.LITTLE_ENDIAN)
            val marker = if (version == 8) 10 else 12
            fun endFields(cp: Int, ansi: Boolean) {
                bytes.putInt(cp).putInt(0).put(if (ansi) 1 else 0)
                if (ansi) bytes.put(cp.toByte())
                if (version == 11) bytes.putInt(3)
            }
            fun record(cp: Int, seconds: Double?) {
                bytes.putInt(cp).put(0).putInt(if (seconds == null) 0 else 1)
                if (seconds != null) bytes.putDouble(seconds).putInt(0)
                bytes.putInt(0)
                endFields(cp, cp < 128)
            }
            bytes.putInt(version).putInt(4)
            val eventStart = bytes.position()
            bytes.putInt(0x120).put(0).putInt(0).putInt(1).putInt(marker)
            bytes.position(eventStart + 26)
            bytes.put(4)
            bytes.position(eventStart + 13 + 1044)
            endFields(32, version == 8)
            record('A'.code, 2.0)
            record('你'.code, null)
            record(10, 4.0)
            val fixture = bytes.array().copyOf(bytes.position())
            val result = decodePowerKaraokeLyrics(fixture, extension)
            assertNotNull(result)
            assertTrue(result!!.contains("""<p begin="2000ms" end="4000ms">A你</p>"""))
            assertNull(decodePowerKaraokeLyrics(fixture.copyOf(300), extension))
        }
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
