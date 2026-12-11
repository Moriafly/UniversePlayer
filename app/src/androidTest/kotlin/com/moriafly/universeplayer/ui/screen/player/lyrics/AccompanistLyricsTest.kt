package com.moriafly.universeplayer.ui.screen.player.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.LyricWord
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccompanistLyricsTest {
    @Test
    fun enhancedLrcKeepsTextAndUsesNextTimestampForOpenWord() {
        val line = parseLyrics("[00:02.000]♪ <00:02.150>🌙 <00:02.900>rise!").single()
        val karaoke = checkNotNull(line.toAccompanistKaraokeLine(nextLineTime = 4_000))

        assertEquals(listOf("♪ 🌙 ", "rise!"), karaoke.syllables.map { it.content })
        assertEquals(listOf(2_150, 2_900), karaoke.syllables.map { it.start })
        assertEquals(listOf(2_900, 4_000), karaoke.syllables.map { it.end })
        assertEquals(2_000, karaoke.start)
        assertEquals(4_000, karaoke.end)
    }

    @Test
    fun explicitWordEndsAndTextAfterTheFinalWordArePreserved() {
        val line = LyricLine(
            timeMillis = 2_000,
            text = "One, two.",
            words = listOf(LyricWord(2_000, 0, 3, 2_250), LyricWord(2_500, 5, 8, 2_800)),
            endMillis = 3_000,
        )
        val karaoke = checkNotNull(line.toAccompanistKaraokeLine(nextLineTime = 4_000))

        assertEquals(line.text, karaoke.syllables.joinToString("") { it.content })
        assertEquals(listOf(2_250, 2_800), karaoke.syllables.map { it.end })
        assertEquals(3_000, karaoke.end)
    }

    @Test
    fun untimedAndLineTimedLyricsCanUseTheSyncedTextComponent() {
        val untimed = LyricLine(-1, "Opening")
        val timed = LyricLine(1_500, "First line")
        val invalidWords = timed.copy(words = listOf(LyricWord(1_500, 0, 40)))
        assertNull(untimed.toAccompanistKaraokeLine(nextLineTime = null))
        assertNull(timed.toAccompanistKaraokeLine(nextLineTime = 3_000))
        assertNull(invalidWords.toAccompanistKaraokeLine(nextLineTime = 3_000))
        assertEquals("Opening", untimed.toAccompanistSyncedLine(nextLineTime = null).content)
        assertEquals(3_000, timed.toAccompanistSyncedLine(nextLineTime = 3_000).end)
    }
}
