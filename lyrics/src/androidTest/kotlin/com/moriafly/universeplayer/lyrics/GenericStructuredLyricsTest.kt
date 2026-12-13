package com.moriafly.universeplayer.lyrics

import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

class GenericStructuredLyricsTest {
    @Test
    fun importedLrclibResponsePrefersSyncedLyricsAndRetainsPlainFallback() {
        val synced = decode("song.json", """{"trackName":"metadata","plainLyrics":"Ignore fallback","syncedLyrics":"[00:01.25]First\n[00:03.400]Second"}""")
        assertEquals(listOf(1250L to "First", 3400L to "Second"), parseLyrics(synced!!).map { it.timeMillis to it.text })
        assertEquals("Plain only", decode("song.json", """{"syncedLyrics":null,"plainLyrics":"Plain only","trackName":"ignored"}"""))
    }

    @Test
    fun importedSpotifyBundleUsesNativeMillisecondStampsAndDoesNotTimeUnsyncedData() {
        val synced = """
            {"lyrics":{"syncType":"LINE_SYNCED","provider":"ignored","lines":[
                {"startTimeMs":"1327","endTimeMs":"2214","words":"Original","translation":"译词"},
                {"startTimeMs":"2300","endTimeMs":"0","words":"Second"}
            ]}}
        """.trimIndent()
        val lines = parseLyrics(decode("song.json", synced)!!)
        assertEquals(1327L, lines[0].timeMillis)
        assertEquals("Original", lines[0].text)
        assertEquals(2214L, lines[0].endMillis)
        assertEquals("译词", lines[0].companions.single().text)
        assertEquals("Plain one\nPlain two", decode("track.json", """{"lyrics":{"syncType":"UNSYNCED","lines":[{"words":"Plain one","startTimeMs":"0"},{"words":"Plain two","startTimeMs":"0"}]}}"""))
    }

    @Test
    fun yamlPreservesPlainWordsAndStructuredTranslationAndPronunciation() {
        val yaml = """
            lyrics:
              - lyric: On
                startSeconds: 1.25
                endTimeMs: 3400
                translation: 开启
                pronunciation: kāiqǐ
              - lyric: 2026-12-13
                timeMs: 3800
        """.trimIndent()
        for (file in listOf("track.yaml", "track.yml")) {
            val lines = parseLyrics(decode(file, yaml)!!)
            assertEquals(listOf(1250L to "On", 3800L to "2026-12-13"), lines.map { it.timeMillis to it.text })
            assertEquals(listOf(LyricCompanionKind.TRANSLATION, LyricCompanionKind.PRONUNCIATION), lines[0].companions.map { it.kind })
        }
        assertEquals("First\nSecond", decode("track.yaml", "plainLyrics: |\n  First\n  Second"))
    }

    @Test
    fun rejectsRecursiveContentAndGeneralMetadataInsteadOfTreatingItAsLyrics() {
        assertNull(decode("not.json", """{"meta":{"lyrics":"Do not recurse"},"artist":"ignore"}"""))
        assertNull(decode("not.json", """{"lines":[{"text":"not a lyric record"}]}"""))
        assertNull(decode("not.json", """{"lyrics":"first","lyrics":"second"}"""))
        assertNull(decode("not.json", """{"lyrics":"first"}{"lyrics":"second"}"""))
        assertNull(decode("not.yaml", "plainLyrics: &alias One\nlyrics: *alias"))
        assertNull(decode("not.yaml", "plainLyrics: !!str One"))
        assertNull(decode("not.yaml", "plainLyrics: first\nplainLyrics: second"))
        assertNull(decode("not.yaml", "plainLyrics: first\n---\nplainLyrics: second"))
    }

    private fun decode(name: String, text: String): String? = decodeLyricFile(text.encodeToByteArray(), name)
}
