package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.LyricWord
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdditionalMarkupLyricsTest {
    @Test
    fun cmmlUsesNptClipDescriptionsAndIgnoresLinkedResources() {
        val source = """
            <?xml version="1.0"?>
            <!DOCTYPE cmml SYSTEM "https://invalid.example/cmml.dtd">
            <cmml>
              <head><title>Metadata</title></head>
              <clip start="npt:0:02.500" end="npt:3.8">
                <a href="https://invalid.example/a">Do not show</a>
                <desc>Hello &amp; welcome<br/>Next</desc>
              </clip>
              <clip start="5"><img src="https://invalid.example/b"/></clip>
            </cmml>
        """.trimIndent()
        assertEquals(LyricsFormat.CMML, lyricsFormat(source))
        assertEquals(listOf(LyricLine(2500, "Hello & welcome\nNext", endMillis = 3800)), parseLyrics(source))
    }

    @Test
    fun samiUsesOneLanguageAndAnEmptySyncClosesThePriorLine() {
        val source = """
            <SAMI><HEAD><STYLE>.en { Name: English; }</STYLE></HEAD><BODY>
            <SYNC Start=1200><P Class=en>Hi<br>there<P Class=fr>Salut
            <SYNC Start=2600><P Class=en>&nbsp;
            <SYNC Start='3000'><P Class=fr>Ne pas alterner
            <SYNC Start="4000"><P Class=en>Next &amp; final
            </BODY></SAMI>
        """.trimIndent()
        assertEquals(LyricsFormat.SAMI, lyricsFormat(source))
        assertEquals(listOf(
            LyricLine(1200, "Hi\nthere", endMillis = 2600),
            LyricLine(4000, "Next & final"),
        ), parseLyrics(source))
    }

    @Test
    fun realTextHandlesClockCuesClearingAndLineBreaks() {
        val source = """
            <window duration="2.0">
            <time begin="0:01.250" end="0:02.500"/><clear/>One<br/>line
            <time begin="4.0"/><clear/><b>Two</b><!-- <time begin="99"/> -->
            </window>
        """.trimIndent()
        assertEquals(LyricsFormat.REALTEXT, lyricsFormat(source))
        assertEquals(listOf(
            LyricLine(1250, "One\nline", endMillis = 2500),
            LyricLine(4000, "Two", endMillis = 6000),
        ), parseLyrics(source))
    }

    @Test
    fun usfReadsTextNotImagesAndRejectsInternalEntityDeclarations() {
        val source = """
            <?xml version="1.0"?>
            <!DOCTYPE USFSubtitles SYSTEM "https://invalid.example/subtitles.dtd">
            <USFSubtitles version="1.0">
              <metadata><title>Title</title></metadata>
              <subtitles>
                <subtitle start="00:00:01.200" stop="00:00:03.500">
                  <text>Good <b>song</b><br/>next</text>
                  <image>https://invalid.example/cover.png</image>
                </subtitle>
              </subtitles>
            </USFSubtitles>
        """.trimIndent()
        assertEquals(LyricsFormat.USF, lyricsFormat(source))
        assertEquals(listOf(LyricLine(1200, "Good song\nnext", endMillis = 3500)), parseLyrics(source))
        val unsafe = """
            <!DOCTYPE USFSubtitles [<!ENTITY ext SYSTEM "https://invalid.example/private">]>
            <USFSubtitles><subtitles>
                <subtitle start="00:00:01.200"><text>&ext;</text></subtitle>
            </subtitles></USFSubtitles>
        """.trimIndent()
        assertEquals(LyricsFormat.USF, lyricsFormat(unsafe))
        assertTrue(parseLyrics(unsafe).isEmpty())
    }

    @Test
    fun ttxtReadsSampleBoundariesEmptyClearAndCharacterRanges() {
        val source = """
            <?xml version="1.0"?>
            <TextStream version="1.0">
              <TextStreamHeader/>
              <TextSample sampleTime="00:00:01.200" text="'A' 'B'">
                <Karaoke startTime="0">
                  <KaraokeRange fromChar="0" toChar="1" endTime="0.4"/>
                  <KaraokeRange fromChar="2" toChar="3" endTime="1.0"/>
                </Karaoke>
              </TextSample>
              <TextSample sampleTime="2.5" text=""/>
            </TextStream>
        """.trimIndent()
        assertEquals(LyricsFormat.TTXT, lyricsFormat(source))
        assertEquals(
            LyricLine(1200, "A\nB", listOf(LyricWord(1200, 0, 1, 1600), LyricWord(1600, 2, 3, 2200)), endMillis = 2500),
            parseLyrics(source).single(),
        )
    }

    @Test
    fun texmlAdvancesBlankSamplesAndReadsKaraokeMarkerClock() {
        val source = """
            <?xml version="1.0"?>
            <?quicktime type="application/x-quicktime-texml"?>
            <text3GTrack timeScale="600">
              <sample duration="300"><sampleData/></sample>
              <sample duration="600">
                <sampleData>
                  <text styleID="1"><marker id="s"/>Hello<marker id="e"/> world</text>
                  <karaoke startTime="120"><run duration="180" startMarker="s" endMarker="e"/></karaoke>
                </sampleData>
              </sample>
            </text3GTrack>
        """.trimIndent()
        assertEquals(LyricsFormat.TEXML, lyricsFormat(source))
        assertEquals(
            LyricLine(500, "Hello world", listOf(LyricWord(700, 0, 5, 1000)), endMillis = 1500),
            parseLyrics(source).single(),
        )
    }

    @Test
    fun smilHandlesDeclaredSequenceAndInlineTemporalMarkersOnly() {
        val sequence = """
            <smil xmlns="http://www.w3.org/ns/SMIL"><body>
              <seq begin="1s">
                <text src="https://invalid.example/lyrics.txt" dur="1s"/>
                <smilText dur="2.5s">One<tev next="0.5s"/> two<clear begin="2s"/>Three</smilText>
                <smilText dur="1s">Last</smilText>
              </seq>
            </body></smil>
        """.trimIndent()
        assertEquals(LyricsFormat.SMIL, lyricsFormat(sequence))
        assertEquals(listOf(
            LyricLine(2000, "One", endMillis = 2500),
            LyricLine(2500, "One two", endMillis = 4000),
            LyricLine(4000, "Three", endMillis = 4500),
            LyricLine(4500, "Last", endMillis = 5500),
        ), parseLyrics(sequence))
        val bodySequence = """<smil><body><smilText dur="1s">A</smilText><smilText dur="1s">B</smilText></body></smil>"""
        assertEquals(listOf(0L, 1000L), parseLyrics(bodySequence).map(LyricLine::timeMillis))
        val fragment = """<smilText begin="0.25s" dur="500ms">Standalone</smilText>"""
        assertEquals(LyricsFormat.SMILTEXT, lyricsFormat(fragment))
        assertEquals(listOf(LyricLine(250, "Standalone", endMillis = 750)), parseLyrics(fragment))
        assertTrue(parseLyrics("""<smil><body><text src="file:///ignored.lrc"/></body></smil>""").isEmpty())
    }
}
