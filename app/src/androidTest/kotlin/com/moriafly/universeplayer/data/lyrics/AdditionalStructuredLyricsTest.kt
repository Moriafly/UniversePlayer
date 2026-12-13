package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricCompanion
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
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
class AdditionalStructuredLyricsTest {
    @Test
    fun lyricsfileReadsYamlQuotesWordsAndPlainFallback() {
        val sync = """
            %YAML 1.2
            ---
            version: '1.0'
            metadata: {title: "First: a test", artist: 'Test Artist'}
            lines:
              - text: "Song: one"
                start_ms: 01000
                end_ms: 1700
                words:
                  - {text: "Song: ", start_ms: 1000, end_ms: 1400}
                  - {text: one, start_ms: 1400, end_ms: 1700}
            plain: Not the synchronized phrase
        """.trimIndent()
        assertEquals(LyricsFormat.LYRICSFILE, lyricsFormat(sync))
        assertTrue(canSaveLyrics(sync))
        val line = parseLyrics(sync).single()
        assertEquals("Song: one", line.text)
        assertEquals(1000L, line.timeMillis)
        assertEquals(1700L, line.endMillis)
        assertEquals(listOf("Song: ", "one"), line.words.map { line.text.substring(it.start, it.end) })
        assertEquals(listOf(1400L, 1700L), line.words.map { it.endMillis })

        val plain = """
            version: '1.0'
            metadata:
              title: Test
              artist: Test
            plain: |
              Unsynchronized one
              Unsynchronized two
        """.trimIndent()
        assertEquals(listOf("Unsynchronized one", "Unsynchronized two"), parseLyrics(plain).map { it.text })
        assertTrue(parseLyrics(plain).all { it.timeMillis == -1L })
        assertFalse(canSaveLyrics(plain.replace("1.0", "2.0")))
    }

    @Test
    fun lyricsfileRejectsDuplicateKeysAndAliases() {
        val invalid = """
            version: '1.0'
            metadata: {}
            plain: First
            plain: Second
        """.trimIndent()
        assertFalse(canSaveLyrics(invalid))
        val alias = """
            version: '1.0'
            metadata: {artist: &artist Artist}
            plain: *artist
        """.trimIndent()
        assertFalse(canSaveLyrics(alias))
    }

    @Test
    fun lddcTracksKeepWordRangesAndCompanions() {
        val source = """
            {
              "version":1, "info":{"source":"Local"}, "tags":{},
              "lyrics": {
                "orig":[[3000,3900,[[3000,3500,"Hi "],[3500,3900,"你"]]]],
                "ts":[[3000,3900,[[null,null,"你好"]]]],
                "roma":[[3000,null,[[null,null,"Hi ni"]]]]
              }
            }
        """.trimIndent()
        assertEquals(LyricsFormat.LDDC, lyricsFormat(source))
        val line = parseLyrics(source).single()
        assertEquals("Hi 你", line.text)
        assertEquals(3900L, line.endMillis)
        assertEquals(listOf(3500L, 3900L), line.words.map { it.endMillis })
        assertEquals(listOf(
            LyricCompanion(LyricCompanionKind.TRANSLATION, "你好"),
            LyricCompanion(LyricCompanionKind.PRONUNCIATION, "Hi ni"),
        ), line.companions)
    }

    @Test
    fun lylHasAbsoluteEndAndLysUsesSyllableDurations() {
        val lyl = "[type:LyricifyLines]\n[1000,2300]One"
        assertEquals(LyricsFormat.LYL, lyricsFormat(lyl))
        assertEquals(2300L, parseLyrics(lyl).single().endMillis)
        val lys = "[4]Hi (1000,200)你(1200,300)\n[6]Ah(1000,400)"
        assertEquals(LyricsFormat.LYS, lyricsFormat(lys))
        val line = parseLyrics(lys).single()
        assertEquals("Hi 你", line.text)
        assertEquals(1500L, line.endMillis)
        assertEquals(listOf(1200L, 1500L), line.words.map { it.endMillis })
        assertEquals(listOf(LyricCompanion(LyricCompanionKind.BACKGROUND, "Ah")), line.companions)
    }

    @Test
    fun lqeCombinesOnlyMatchingRowsAndRejectsNestedOrUnknownBlocks() {
        val source = """
            [Lyricify Quick Export]
            [version:1.0]
            [lyrics: format@Lyricify Syllable]
            [4]Hi(1000,200)
            [4]Bye(1500,300)
            [translation: format@LRC]
            [00:01.500]再见
            [pronunciation: format@LRC, language@romaji]
            [00:01.000]Hai
        """.trimIndent()
        assertEquals(LyricsFormat.LQE, lyricsFormat(source))
        val (one, two) = parseLyrics(source)
        assertEquals(listOf(LyricCompanion(LyricCompanionKind.PRONUNCIATION, "Hai")), one.companions)
        assertEquals(listOf(LyricCompanion(LyricCompanionKind.TRANSLATION, "再见")), two.companions)
        assertFalse(canSaveLyrics("[Lyricify Quick Export]\n[lyrics: format@LQE]\n$source"))
        assertFalse(canSaveLyrics(source.replace("version:1.0", "version:9.0")))
    }
}
