package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.LyricTimeline
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.canSaveLyrics
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdditionalLyricsFormatsTest {
    @Test
    fun splPreservesWordBoundsAndBothKindsOfTranslation() {
        val source = """
            [00:01.000000]<00:01.250>你[00:02.000]好[00:03.000]
            [awlrc:lrc:SGk=]
            Hello
            [00:01.000]Hi
            [00:04.000]下一句
            [00:05.000]
            [00:05.000]不产生空歌词
        """.trimIndent()
        assertEquals(LyricsFormat.SPL, lyricsFormat(source))
        assertTrue(canSaveLyrics(source))
        val lines = parseLyrics(source)
        assertEquals(listOf("你好", "下一句", "不产生空歌词"), lines.map { it.text })
        assertEquals(listOf(3000L, 5000L, null), lines.map { it.endMillis })
        assertEquals(listOf(1250L, 2000L), lines.first().words.map { it.timeMillis })
        assertEquals(listOf(2000L, 3000L), lines.first().words.map { it.endMillis })
        assertEquals(listOf("你", "好"), lines.first().words.map { lines.first().text.substring(it.start, it.end) })
        assertEquals(listOf("Hello", "Hi"), lines.first().companions.map { it.text })
        assertTrue(lines.first().companions.all { it.kind == LyricCompanionKind.TRANSLATION })
    }

    @Test
    fun splIgnoresDecreasingWordMarkersAndKeepsRepeatedLineTimes() {
        val source = """
            [offset:+100]
            [00:01.000]A[00:02.000]B[00:01.500]C[00:03.000]
            [00:10.000][00:12.000]Again
        """.trimIndent()
        val lines = parseLyrics(source)
        assertEquals(listOf(1100L, 10100L, 12100L), lines.map { it.timeMillis })
        assertEquals(listOf("ABC", "Again", "Again"), lines.map { it.text })
        assertEquals(listOf(1100L, 2100L), lines.first().words.map { it.timeMillis })
        assertEquals(3100L, lines.first().endMillis)
    }

    @Test
    fun subRipKeepsBoundsMultilineLyricsAndPlaybackGap() {
        val source = "\uFEFF" + """
            1
            00:00:01,250 --> 00:00:02,500
            <i>你</i>
            好 &amp; Hi

            2
            00:00:03,000 --> 00:00:04,000
            Next
        """.trimIndent().replace("\n", "\r\n")
        assertEquals(LyricsFormat.SRT, lyricsFormat(source))
        val lines = parseLyrics(source)
        assertEquals(listOf(1250L, 3000L), lines.map { it.timeMillis })
        assertEquals(listOf(2500L, 4000L), lines.map { it.endMillis })
        assertEquals("你\n好 & Hi", lines.first().text)
        assertEquals(0, LyricTimeline(lines).activeIndex(2499))
        assertEquals(-1, LyricTimeline(lines).activeIndex(2500))
        assertFalse(canSaveLyrics("1\n00:00:05,000 --> 00:00:01,000\nBroken"))
    }

    @Test
    fun webVttSkipsMetadataAndIdentifiersWhileKeepingCueBounds() {
        val source = """
            WEBVTT - lyrics
            Kind: captions

            NOTE this should not become a lyric
            00:00.000 --> 00:09.000

            STYLE
            ::cue { color: red; }

            chorus
            00:01.125 --> 00:02.225 align:start
            <v Singer><c.name>Hey</c> <00:01.800>there</v>
        """.trimIndent()
        assertEquals(LyricsFormat.WEBVTT, lyricsFormat(source))
        val cue = parseLyrics(source).single()
        assertEquals(1125L, cue.timeMillis)
        assertEquals(2225L, cue.endMillis)
        assertEquals("Hey there", cue.text)
        assertFalse(canSaveLyrics("WEBVTT\n\nNOTE no cues"))
    }

    @Test
    fun assAndSsaRespectDialogueFieldsIgnoreDrawingsAndKeepCommas() {
        val ass = """
            [Script Info]
            ScriptType: v4.00+
            [Events]
            Format: Layer, End, Start, Text
            Comment: 0,0:00:06.00,0:00:05.00,Comment
            Dialogue: 0,0:00:04.02,0:00:02.35,{\i1}Hey, there\NNext
            Dialogue: 0,0:00:06.00,0:00:05.00,{\p1}m 0 0 l 1 1
        """.trimIndent()
        assertEquals(LyricsFormat.ASS, lyricsFormat(ass))
        val cue = parseLyrics(ass).single()
        assertEquals(2350L, cue.timeMillis)
        assertEquals(4020L, cue.endMillis)
        assertEquals("Hey, there\nNext", cue.text)

        val ssa = """
            [Script Info]
            ScriptType: v4.00
            [Events]
            Dialogue: Marked=0,0:00:01.03,0:00:02.00,Default,,0000,0000,0000,,Hello
        """.trimIndent()
        assertEquals(LyricsFormat.SSA, lyricsFormat(ssa))
        assertEquals(1030L, parseLyrics(ssa).single().timeMillis)
        assertTrue(canSaveLyrics(ssa))
    }

    @Test
    fun keepsPlainTextLrcEnhancedLrcAndTtmlWorking() {
        assertEquals("Hello [00:04] world", parseLyrics("Hello [00:04] world").single().text)
        val enhanced = "[00:04.001]<00:04.001>Hel<00:04.250>lo"
        assertEquals(LyricsFormat.LRC, lyricsFormat(enhanced))
        assertEquals(listOf(4001L, 4250L), parseLyrics(enhanced).single().words.map { it.timeMillis })
        val xml = "\uFEFF<tt><body><div><p begin='1s' end='2s'>Hi</p></div></body></tt>"
        assertEquals(LyricsFormat.TTML, lyricsFormat(xml))
        assertEquals("Hi", parseLyrics(xml).single().text)
        assertTrue(canSaveLyrics(xml))
    }
}
