package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricTimeline
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.canSaveLyrics
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdditionalSubtitleClockTest {
    @Test
    fun ttmlFamilyRetainsFrameTickAndDurationTiming() {
        val source = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttp="http://www.w3.org/ns/ttml#parameter"
                ttp:frameRate="25" ttp:subFrameRate="2" ttp:tickRate="100">
              <body><div>
                <p begin="00:00:01:12.1" dur="75t"><span begin="150t" dur="5f">One</span></p>
                <p begin="0.1m" end="7s">Two</p>
              </div></body>
            </tt>
        """.trimIndent()
        for (suffix in listOf("ttml", "ttml2", "dfxp", "itt")) {
            val text = requireNotNull(decodeLyricFile(source.toByteArray(), "test.$suffix"))
            assertEquals(LyricsFormat.TTML, lyricsFormat(text))
            val (first, second) = parseLyrics(text)
            assertEquals(1500L, first.timeMillis)
            assertEquals(2250L, first.endMillis)
            assertEquals(1500L, first.words.single().timeMillis)
            assertEquals(1700L, first.words.single().endMillis)
            assertEquals(6000L, second.timeMillis)
        }
        val multiplier = """
            <tt xmlns:ttp="http://www.w3.org/ns/ttml#parameter" ttp:frameRate="30"
              ttp:frameRateMultiplier="1000 1001"><body><p begin="30f" end="60f">Fractional</p></body></tt>
        """.trimIndent()
        assertEquals(1001L, parseLyrics(multiplier).single().timeMillis)
        assertEquals(2002L, parseLyrics(multiplier).single().endMillis)
        assertFalse(canSaveLyrics("<tt><body><p begin='00:00:01:99'>Bad</p></body></tt>"))
        assertFalse(canSaveLyrics("<tt><body><p begin='1s' end='2s'>&missing;</p></body></tt>"))
    }

    @Test
    fun qtTextUsesTicksAndBlankSamplesCreateGaps() {
        val source = """
            {QTtext}{timescale:30}
            [00:00:01.15]
            {italic}One
            [00:00:02.00]
            [00:00:04.00]Two
            [00:00:05.00]
        """.trimIndent()
        assertEquals(LyricsFormat.QTTEXT, lyricsFormat(source))
        val lines = parseLyrics(source)
        assertEquals(listOf("One", "Two"), lines.map { it.text })
        assertEquals(listOf(1500L, 4000L), lines.map { it.timeMillis })
        assertEquals(listOf(2000L, 5000L), lines.map { it.endMillis })
        assertEquals(-1, LyricTimeline(lines).activeIndex(3000))
        val relative = "{QTtext}{timeScale:100}{timeStamps:relative}\n[00:00:01.50]First\n[00:00:00.25]Second"
        assertEquals(listOf(1500L, 1750L), parseLyrics(relative).map { it.timeMillis })
    }

    @Test
    fun workshopVariantsUseTextAndTimingOnly() {
        val vsf = "{* VIPLAY SUBTITLE FILE *}\n00:00:01,550-00:00:02,000=One|Two"
        assertEquals(LyricsFormat.VSF, lyricsFormat(vsf))
        assertEquals("One\nTwo", parseLyrics(vsf).single().text)
        assertEquals(1550L, parseLyrics(vsf).single().timeMillis)
        val s2k = ";Set.Time.Start=1500\n;Set.Font.Color=#fff\nHi\n;Set.Time.Start=2100\n \n;Set.Time.Start=3400\nNext"
        assertEquals(LyricsFormat.S2K, lyricsFormat(s2k))
        assertEquals(listOf("Hi", "Next"), parseLyrics(s2k).map { it.text })
        assertEquals(2100L, parseLyrics(s2k).first().endMillis)
        val ssts = "SST 2.0.73\n[TITLES]\nfps=25.00\n1\tDefault\t00:00:01.25\t00:00:02.50\tOne~Two\tSubRip"
        assertEquals(LyricsFormat.SSTS, lyricsFormat(ssts))
        assertEquals(1250L, parseLyrics(ssts).single().timeMillis)
        assertEquals("One\nTwo", parseLyrics(ssts).single().text)
        val sst = "SST 2.0.73\n[PROPERTIES]\nFrameRate=25\n[SCRIPT]\n1250\t2750\t{\\rtf1{\\fonttbl{\\f0 Arial;}}\\f0 Caf\\'e9\\par World}~"
        assertEquals(LyricsFormat.STREAM_SST, lyricsFormat(sst))
        assertEquals("Café\nWorld", parseLyrics(sst).single().text)
        assertEquals(2750L, parseLyrics(sst).single().endMillis)
    }

    @Test
    fun bitmapFilesAreNotImportedAsText() {
        assertNull(decodeLyricFile("# VobSub index file, v7".toByteArray(), "movie.idx"))
        assertNull(decodeLyricFile("# VobSub index file, v7".toByteArray(), "renamed.txt"))
        assertNull(decodeLyricFile(byteArrayOf(0, 0, 1, 0xba.toByte()), "movie.sub"))
        assertNull(decodeLyricFile("PGfile".toByteArray(), "movie.sup"))
    }
}
