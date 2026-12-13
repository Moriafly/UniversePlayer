package com.moriafly.universeplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RhythmLyricsTest {
    @Test fun chartUsesTempoChangeAndPhraseBoundaries() {
        assertEquals(LyricsFormat.CHART, lyricsFormat(chart))
        val parsed = parseLyrics(chart)
        assertEquals(listOf("Hello 人 world", "Second phrase"), parsed.map(LyricLine::text))
        assertEquals(listOf(750L, 2000L), parsed.map(LyricLine::timeMillis))
        assertEquals(listOf(2000L, 3000L), parsed.map(LyricLine::endMillis))
        val line = parsed.first()
        assertEquals(listOf("Hel", "lo", "人 world"), line.words.map { line.text.substring(it.start, it.end) })
        assertEquals(listOf(750L, 1000L, 1500L), line.words.map(LyricWord::timeMillis))
    }

    @Test fun chartRejectsMissingTempoAndIgnoresInstrumentEvents() {
        assertTrue(decodeLyricFile(chart.replace("0 = B 120000", "0 = TS 4").encodeToByteArray(), "fixture.chart") == null)
        val noGlobal = chart.replace("[Events]", "[ExpertSingle]")
        assertTrue(decodeLyricFile(noGlobal.encodeToByteArray(), "fixture.chart") == null)
    }

    @Test fun ultraStarKeepsSyllableTimingGapWhitespaceAndDuetOrder() {
        val source = """
            #TITLE:Test
            #BPM:120,0
            #GAP:-50
            P1
            : 4 2 0 Hel
            * 6 2 2 lo
            R 10 2 0  🌍
            - 15
            F 18 4 0 Today
            P2
            G 0 2 0 Earlier
            E
            : 99 1 0 Ignored
        """.trimIndent()
        assertEquals(LyricsFormat.ULTRASTAR, lyricsFormat(source))
        val parsed = parseLyrics(source)
        assertEquals(listOf("Earlier", "Hello 🌍", "Today"), parsed.map(LyricLine::text))
        val line = parsed[1]
        assertEquals(450L, line.timeMillis)
        assertEquals(1450L, line.endMillis)
        assertEquals(listOf("Hel", "lo", "🌍"), line.words.map { line.text.substring(it.start, it.end) })
    }

    @Test fun ultraStarRelativeBasesAreIndependent() {
        val source = """
            #BPM:150
            #GAP:1000
            #RELATIVE:yes
            P1
            : 0 2 0 Alpha
            - 8 10
            P2
            : 3 2 0 Beta
            - 7 40
            P1
            : 4 2 0 Gamma
            E
        """.trimIndent()
        assertEquals(listOf(1000L, 1300L, 2400L), parseLyrics(source).map(LyricLine::timeMillis))
        assertTrue(decodeLyricFile(source.replace("#RELATIVE:yes", "#RELATIVE:no").encodeToByteArray(), "fixture.ultrastar") == null)
        assertEquals(LyricsFormat.TEXT, lyricsFormat("#BPM:120\nordinary text"))
    }

    @Test fun ultraStarVersionTwoBpmAlreadyContainsTheFactorOfFour() {
        val file = "#VERSION:2.0.0\n#BPM:480\n: 4 2 0 Hi\nE"
        assertEquals(500L, parseLyrics(file).single().timeMillis)
        assertNull(decodeLyricFile(file.replace("2.0.0", "3.0.0").encodeToByteArray(), "fixture.ultrastar"))
    }

    companion object {
        val chart = """
            [Song]
            {
                Resolution = 192
                Offset = 0.5
            }
            [SyncTrack]
            {
                0 = B 120000
                192 = B 60000
            }
            [Events]
            {
                40 = E "section Do not display"
                50 = E "lyric Outside"
                70 = E "phrase_start"
                96 = E "lyric Hel-"
                192 = E "lyric lo"
                250 = E "lyric +"
                288 = E "lyric 人_world"
                384 = E "phrase_start"
                384 = E "lyric Second"
                480 = E "lyric phrase"
                576 = E "phrase_end"
            }
        """.trimIndent()
    }
}
