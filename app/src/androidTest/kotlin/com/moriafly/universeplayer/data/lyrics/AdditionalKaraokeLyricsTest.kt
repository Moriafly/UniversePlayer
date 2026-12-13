package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import com.moriafly.universeplayer.lyrics.readHrcFile
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdditionalKaraokeLyricsTest {
    @Test
    fun trcDurationsAreCumulativeAndKeepRepeatedTimestamps() {
        val source = """
            [offset:+50]
            [00:02.00][00:04.000]<200>练<350>习<100>!
        """.trimIndent()
        assertEquals(LyricsFormat.TRC, lyricsFormat(source))
        val lines = parseLyrics(source)
        assertEquals(listOf(2050L, 4050L), lines.map(LyricLine::timeMillis))
        assertEquals(listOf(2700L, 4700L), lines.map(LyricLine::endMillis))
        assertEquals(listOf(2050L, 2250L, 2600L), lines.first().words.map { it.timeMillis })
        assertEquals("练习!", lines.first().text)
    }

    @Test
    fun kscAcceptsGroupedWordsAndQuotedApostrophesWithoutRunningScript() {
        val source = """
            karaoke := CreateKaraokeObject;
            karaoke.Font('Test', 19, false);
            karaoke.add('00:02.500', '00:03.000', '[I''m ]你', '350,150');
        """.trimIndent()
        assertEquals(LyricsFormat.KSC, lyricsFormat(source))
        val line = parseLyrics(source).single()
        assertEquals("I'm 你", line.text)
        assertEquals(3000L, line.endMillis)
        assertEquals(listOf(2500L, 2850L), line.words.map { it.timeMillis })
        assertEquals(listOf("I'm ", "你"), line.words.map { line.text.substring(it.start, it.end) })
    }

    @Test
    fun hrcHasDurationsPerOccurrenceAndPositiveOffsetMovesEarlier() {
        val source = """
            [offset:50];
            haplayer.lrc('<1000,2000><4000,5200>', '<🌙><I'm here>', '<400,600><800,400>');
        """.trimIndent()
        assertEquals(LyricsFormat.HRC, lyricsFormat(source))
        val lines = parseLyrics(source)
        assertEquals(listOf(950L, 3950L), lines.map(LyricLine::timeMillis))
        assertEquals(listOf(1950L, 5150L), lines.map(LyricLine::endMillis))
        assertEquals(listOf(950L, 1350L), lines.first().words.map { it.timeMillis })
        assertEquals(listOf(3950L, 4750L), lines.last().words.map { it.timeMillis })
        assertEquals(listOf("🌙", "I'm here"), lines.first().words.map { lines.first().text.substring(it.start, it.end) })
    }

    @Test
    fun hrcNativeContainerRejectsTruncationGenericZlibAndExcessiveInflation() {
        val source = "haplayer.lrc('<100,200>','<吗>','<100>');"
        val bytes = deflate(source)
        assertEquals(source, readHrcFile(bytes))
        assertNull(readHrcFile(bytes.copyOf(bytes.size - 1)))
        assertNull(readHrcFile(deflate("not HRC")))
        assertNull(readHrcFile(deflate(source + "A".repeat(1024 * 1024))))
    }

    @Test
    fun wsyUsesNativeWordWindowsAndDoesNotFabricateTimingsForUnmatchedText() {
        val source = """
            <?xml version="1.0"?>
            <wsy>
              <info><title>Fixture</title></info>
              <line>
                <linestring>星 &amp; 月</linestring>
                <word><wordstring>星</wordstring><starttime>100</starttime><endtime>200</endtime></word>
                <word><wordstring><![CDATA[&]]></wordstring><starttime>300</starttime><endtime>400</endtime></word>
                <word><wordstring>月</wordstring><starttime>550</starttime><endtime>700</endtime></word>
              </line>
              <line>
                <linestring>Another line</linestring>
                <word><wordstring>different</wordstring><starttime>800</starttime><endtime>950</endtime></word>
              </line>
            </wsy>
        """.trimIndent()
        assertEquals(LyricsFormat.WSY, lyricsFormat(source))
        val lines = parseLyrics(source)
        assertEquals("星 & 月", lines.first().text)
        assertEquals(listOf(100L, 300L, 550L), lines.first().words.map { it.timeMillis })
        assertEquals(listOf(200L, 400L, 700L), lines.first().words.map { it.endMillis })
        assertEquals(listOf(0, 2, 4), lines.first().words.map { it.start })
        assertTrue(lines.last().words.isEmpty())
        assertEquals(950L, lines.last().endMillis)
    }

    private fun deflate(source: String): ByteArray {
        val output = ByteArrayOutputStream()
        DeflaterOutputStream(output).use { it.write(source.toByteArray(Charsets.UTF_8)) }
        return output.toByteArray()
    }
}
