package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.LyricWord
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class YouTubeSubtitleLyricsTest {
    @Test
    fun json3UsesRelativeSegmentTimingAndSkipsWindowEvents() {
        val source = """
            {"wireMagic":"pb3","events":[
              {"tStartMs":0,"dDurationMs":100,"wWinId":1},
              {"tStartMs":1200,"dDurationMs":1000,"segs":[{"utf8":"唱 "},{"utf8":"歌","tOffsetMs":300}]},
              {"tStartMs":2500,"dDurationMs":400,"segs":[{"utf8":"Just text"}]}]}
        """.trimIndent()
        assertEquals(LyricsFormat.JSON3, lyricsFormat(source))
        val cues = parseLyrics(source)
        assertEquals(listOf("唱 歌", "Just text"), cues.map { it.text })
        assertEquals(listOf(LyricWord(1200, 0, 2, 1500), LyricWord(1500, 2, 3, 2200)), cues[0].words)
        assertEquals(emptyList<LyricWord>(), cues[1].words)
        assertNotEquals(LyricsFormat.JSON3, lyricsFormat("caption($source);"))
        val nested = "{\"events\": [],\"wireMagic\":\"pb3\",\"x\":" + "[".repeat(40) + "0" + "]".repeat(40) + "}"
        assertNotEquals(LyricsFormat.JSON3, lyricsFormat(nested))
    }

    @Test
    fun srv1ConvertsFractionalSecondsAndUnescapesLegacyText() {
        val source = """<?xml version="1.0"?>
            <transcript><text start="1.2345" dur="0.765">we&amp;#39;re<br/>here</text></transcript>
        """.trimIndent()
        assertEquals(LyricsFormat.SRV1, lyricsFormat(source))
        val cue = parseLyrics(source).single()
        assertEquals("we're\nhere", cue.text)
        assertEquals(1235L, cue.timeMillis)
        assertEquals(2000L, cue.endMillis)
    }

    @Test
    fun srv2GroupsAppendElementsAndKeepsTheirWordPositions() {
        val source = """<timedtext>
            <text t="1000" d="900">Stay</text>
            <text t="1250" d="600" append="1"> here</text>
            <text t="2000" d="500">Next</text>
            </timedtext>
        """.trimIndent()
        assertEquals(LyricsFormat.SRV2, lyricsFormat(source))
        val cues = parseLyrics(source)
        assertEquals(listOf("Stay here", "Next"), cues.map { it.text })
        assertEquals(listOf(LyricWord(1000, 0, 4, 1250), LyricWord(1250, 4, 9, 1850)), cues.first().words)
        assertEquals(1900L, cues.first().endMillis)
    }

    @Test
    fun srv3AndYttIgnoreVisualStylesButKeepNestedSpanTiming() {
        val source = """<timedtext format="3"><head><pen id="1" b="1"/></head><body>
            <p t="1500" d="1400"><s p="1">Hello</s><s t="420"> again</s></p>
            </body></timedtext>
        """.trimIndent()
        assertEquals(LyricsFormat.SRV3, lyricsFormat(source))
        val cue = parseLyrics(source).single()
        assertEquals("Hello again", cue.text)
        assertEquals(listOf(LyricWord(1500, 0, 5, 1920), LyricWord(1920, 5, 11, 2900)), cue.words)
    }

    @Test
    fun sbvReadsMultilineCaptionsWithoutInterpretingTimestampRowsAsText() {
        val source = """
            0:00:01.143,0:00:02.204
            first
            second

            0:00:04.048,0:00:05.512
            later
        """.trimIndent()
        assertEquals(LyricsFormat.SBV, lyricsFormat(source))
        val cues = parseLyrics(source)
        assertEquals(listOf("first\nsecond", "later"), cues.map { it.text })
        assertEquals(listOf(1143L, 4048L), cues.map { it.timeMillis })
        assertEquals(listOf(2204L, 5512L), cues.map { it.endMillis })
    }
}
