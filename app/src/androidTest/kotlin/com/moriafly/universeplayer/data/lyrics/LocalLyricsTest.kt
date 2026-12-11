package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricCompanion
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.LyricSyncDocument
import com.moriafly.universeplayer.lyrics.LyricTimeline
import com.moriafly.universeplayer.lyrics.LyricWord
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.canSaveLyrics
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalLyricsTest {
    @Test
    fun playbackDelayShiftsBothEndsOfTheActiveLine() {
        val lines = listOf(LyricLine(1_000, "First", endMillis = 2_000), LyricLine(3_000, "Next"))
        val timeline = LyricTimeline(lines)
        assertEquals(-1, timeline.activeIndex(1_199, delayMillis = 200))
        assertEquals(0, timeline.activeIndex(1_200, delayMillis = 200))
        assertEquals(0, timeline.activeIndex(2_199, delayMillis = 200))
        assertEquals(-1, timeline.activeIndex(2_200, delayMillis = 200))
        assertEquals(1, timeline.activeIndex(2_700, delayMillis = -300))
        assertEquals(0, timeline.anchorIndex(1_199, delayMillis = 200))
        assertEquals(0, timeline.anchorIndex(2_200, delayMillis = 200))
        assertEquals(1, timeline.anchorIndex(3_200, delayMillis = 200))
    }

    @Test
    fun lrcKeepsUntimedTextBetweenWordsAndGroupsTranslation() {
        val lines = parseLyrics(
            """
            [00:04.00][00:08.00]♪ <00:04.00>Wind <00:05.00>rises!
            [00:04.00]风起
            """.trimIndent(),
        )
        assertEquals(listOf(4_000L, 8_000L), lines.map(LyricLine::timeMillis))
        val line = lines.first()
        assertEquals("♪ Wind rises!", line.text)
        assertEquals(listOf("Wind ", "rises!"), line.words.map { line.text.substring(it.start, it.end) })
        assertEquals(listOf(8_000L, 9_000L), lines.last().words.map(LyricWord::timeMillis))
        assertEquals(listOf(LyricCompanion(LyricCompanionKind.TRANSLATION, "风起")), line.companions)
        assertEquals(0, LyricTimeline(lines).activeIndex(7_999))
    }

    @Test
    fun synchronizedAndPlainLinesStayVisibleInOrderWithExactMilliseconds() {
        val source = """
            Opening words
            [00:02.013]First timed line
            Untimed aside [00:01]
            [00:09.147]A later line
            Closing words
        """.trimIndent()
        val lines = parseLyrics(source)
        assertEquals(
            listOf("Opening words", "First timed line", "Untimed aside [00:01]", "A later line", "Closing words"),
            lines.map(LyricLine::text),
        )
        assertEquals(listOf(-1L, 2_013L, -1L, 9_147L, -1L), lines.map(LyricLine::timeMillis))
        val timeline = LyricTimeline(lines)
        assertEquals(1, timeline.activeIndex(9_146))
        assertEquals(3, timeline.activeIndex(9_147))
        assertEquals(9_147L, timeline.nextTime(1))
        assertNull(timeline.nextTime(3))
    }

    @Test
    fun stampingPreservesHeadersWordTimingAndRepeatedTranslations() {
        val original = """
            [ar:Local artist]
            [offset:100]
            [00:04.000][00:08.000]<00:04.000>Wind <00:04.320>rises
            [00:04.000]风起
            [00:08.000]风起
        """.trimIndent()
        val document = LyricSyncDocument(original)
        val first = document.rows.first()
        val stamped = checkNotNull(document.stamp(first, 6_352))
        assertTrue(stamped.startsWith("[ar:Local artist]\n[offset:100]"))
        assertTrue(stamped.contains("[00:06.252][00:10.252]<00:06.252>Wind <00:06.572>rises"))
        val parsed = parseLyrics(stamped)
        assertEquals(listOf(6_352L, 10_352L), parsed.map(LyricLine::timeMillis))
        assertEquals(listOf(6_352L, 6_672L), parsed.first().words.map(LyricWord::timeMillis))
        assertEquals("风起", parsed.last().companions.single().text)
        assertNull(document.stamp(first, 99))
        val independent = LyricSyncDocument("First\n[00:04.000]Second")
        assertNull(independent.stamp(independent.rows.first(), 4_000))

        val shifted = LyricSyncDocument(stamped)
        val cleared = shifted.clear(shifted.rows.first())
        assertEquals(listOf("Wind rises", "风起", "风起"), parseLyrics(cleared).map(LyricLine::text))
        assertTrue(parseLyrics(cleared).none { it.timeMillis >= 0 })
    }

    @Test
    fun identifiesEditableSourceAndRejectsBrokenTtmlBeforeSaving() {
        assertEquals(LyricsFormat.TEXT, lyricsFormat("A line with [00:04] inside"))
        assertEquals(LyricsFormat.LRC, lyricsFormat("[00:04.001]Words"))
        assertEquals(LyricsFormat.TTML, lyricsFormat("<?xml version='1.0'?><tt><body></tt>"))
        assertFalse(canSaveLyrics("<tt><body></tt>"))
        assertTrue(canSaveLyrics("<tt><body><div><p begin='1s'>Visible</p></div></body></tt>"))
        assertFalse(canSaveLyrics("[ar:No content]"))
        assertTrue(lyricSourceFits("界".repeat(349_525)))
        assertFalse(lyricSourceFits("界".repeat(349_526)))
    }

    @Test
    fun ttmlKeepsWordBoundsAndSeparatesInlineAndLinkedText() {
        val lines = parseLyrics(
            """
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:aux="http://music.apple.com/lyric-ttml-internal">
                <head><metadata><aux:iTunesMetadata>
                    <aux:translations><aux:translation>
                        <aux:text for="first">Moonrise</aux:text>
                    </aux:translation></aux:translations>
                    <aux:transliterations><aux:transliteration>
                        <aux:text for="first">tsuki ga noboru</aux:text>
                    </aux:transliteration></aux:transliterations>
                </aux:iTunesMetadata></metadata></head>
                <body><div>
                    <p begin="2.40s" end="4.000" aux:key="first">
                        <span begin="2.40s" end="2.75s">月</span>
                        <span begin="2.80s" end="3.50s">が昇る</span>
                        <span ttm:role="x-translation" xml:lang="zh">月升</span>
                        <span ttm:role="x-roman" xml:lang="ja-Latn">tsuki ga noboru</span>
                    </p>
                    <p begin="00:05.000">遠い海</p>
                </div></body>
            </tt>
            """.trimIndent(),
        )
        val line = lines.first()
        assertEquals(listOf(2_400L, 5_000L), lines.map(LyricLine::timeMillis))
        assertEquals(4_000L, line.endMillis)
        assertEquals("月が昇る", line.text)
        assertEquals(listOf(2_750L, 3_500L), line.words.map(LyricWord::endMillis))
        assertEquals(listOf("月", "が昇る"), line.words.map { line.text.substring(it.start, it.end) })
        assertEquals(
            setOf(
                LyricCompanion(LyricCompanionKind.TRANSLATION, "月升"),
                LyricCompanion(LyricCompanionKind.TRANSLATION, "Moonrise"),
                LyricCompanion(LyricCompanionKind.PRONUNCIATION, "tsuki ga noboru"),
            ),
            line.companions.toSet(),
        )
        assertEquals(3, line.companions.size)
        assertEquals(0, LyricTimeline(lines).activeIndex(3_999))
        assertEquals(-1, LyricTimeline(lines).activeIndex(4_999))
        assertEquals(1, LyricTimeline(lines).activeIndex(5_000))
    }
}
