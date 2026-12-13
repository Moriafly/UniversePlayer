package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExtendedLrcTest {
    @Test
    fun aliasesReadLrcAndEsLyricDoesNotRequireFractionalTimestamps() {
        val lrc = "[00:01]<00:01.200>一<00:01.700>二"
        for (suffix in listOf("lrc", "lrcutf8", "alrc", "elrc", "rlrc", "tlrc")) {
            val source = requireNotNull(decodeLyricFile(lrc.toByteArray(), "song.$suffix"))
            val line = parseLyrics(source).single()
            assertEquals("一二", line.text)
            assertEquals(listOf(1200L, 1700L), line.words.map { it.timeMillis })
        }
        val eslrc = parseLyrics("[00:01]一[00:02]二[00:03]").single()
        assertEquals("一二", eslrc.text)
        assertEquals(listOf(1000L, 2000L), eslrc.words.map { it.timeMillis })
        assertEquals(listOf(2000L, 3000L), eslrc.words.map { it.endMillis })
    }

    @Test
    fun thinkSongsAlrcKeepsRelativeGapsAndRubyText() {
        val source = """
            # Advanced Lyrics File Format (version: 1.0)
            title: Example
            offset: 10
            [00:01.250]<♥>{星|<0.1>ほし}<0.300><0.650>空<1.000>
        """.trimIndent()
        assertEquals(LyricsFormat.ALRC, lyricsFormat(source))
        val line = parseLyrics(source).single()
        assertEquals(1260L, line.timeMillis)
        assertEquals(2260L, line.endMillis)
        assertEquals("星空", line.text)
        assertEquals(listOf(1260L, 1910L), line.words.map { it.timeMillis })
        assertEquals(listOf(1560L, 2260L), line.words.map { it.endMillis })
        assertEquals(LyricCompanionKind.PRONUNCIATION, line.companions.single().kind)
        assertEquals("ほし", line.companions.single().text)
    }

    @Test
    fun lrcV2DraftKeepsExplicitWordEndsAndLineTranslation() {
        val source = """
            [lrc:2.0]
            <c:Verse>
            <00:01.00>A</00:01.40><00:02.00>B</00:02.40><br>
            <00:04.00><t:eng:zho>Hello</t:你好><br>
            </c>
        """.trimIndent()
        assertEquals(LyricsFormat.LRCV2, lyricsFormat(source))
        val (line, translated) = parseLyrics(source)
        assertEquals("AB", line.text)
        assertEquals(listOf(1400L, 2400L), line.words.map { it.endMillis })
        assertEquals(2400L, line.endMillis)
        assertEquals("Hello", translated.text)
        assertEquals("你好", translated.companions.single().text)
    }

    @Test
    fun decodedKuwoLrcxInterpretsOctalKeyAndKeepsText() {
        // 0145 octal = 101: scale divisors 20 and 2, not 145 decimal.
        // a + b = 2000 for a 100 ms offset; a - b = 400 for 200 ms duration.
        val source = "[kuwo:145]\n[00:10.000]<1200,800>一<3500,2500>二"
        assertEquals(LyricsFormat.LRCX, lyricsFormat(source))
        val line = parseLyrics(source).single()
        assertEquals("一二", line.text)
        assertEquals(listOf(10100L, 10300L), line.words.map { it.timeMillis })
        assertEquals(listOf(10300L, 10800L), line.words.map { it.endMillis })
        assertEquals(10800L, line.endMillis)
    }

    @Test
    fun localDecoderSupportsUtf16AndValidLegacyLrcButNotJunk() {
        val source = "[00:01.00]你好"
        val utf16 = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + source.toByteArray(Charsets.UTF_16LE)
        assertEquals(source, decodeLyricFile(utf16))
        assertEquals(source, decodeLyricFile(source.toByteArray(charset("GB18030")), "song.lrc"))
        assertNull(decodeLyricFile(byteArrayOf(0x00, 0x03), "song.lrc"))
        assertNull(decodeLyricFile(ByteArray(1_048_577), "huge.txt"))
    }
}
