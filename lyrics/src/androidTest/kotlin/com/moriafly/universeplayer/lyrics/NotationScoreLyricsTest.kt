package com.moriafly.universeplayer.lyrics

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotationScoreLyricsTest {
    private fun score(extension: String, contents: String): String? {
        val file = File.createTempFile("notation", ".$extension")
        try {
            file.writeText(contents)
            return decodeAdditionalLyricDocument(file, "song.$extension")
        } finally { file.delete() }
    }
    private fun zipped(extension: String, path: String, contents: String): String? {
        val file = File.createTempFile("notation", ".$extension")
        try {
            ZipOutputStream(file.outputStream()).use {
                if (extension == "mxl") {
                    it.putNextEntry(ZipEntry("META-INF/container.xml"))
                    it.write("""<container><rootfiles><rootfile full-path="$path" media-type="application/vnd.recordare.musicxml+xml"/></rootfiles></container>""".toByteArray())
                    it.closeEntry()
                }
                it.putNextEntry(ZipEntry(path))
                it.write(contents.toByteArray())
                it.closeEntry()
            }
            return decodeAdditionalLyricDocument(file, "song.$extension")
        } finally { file.delete() }
    }

    private val musicXml = """
        <!DOCTYPE score-partwise PUBLIC "-//Recordare//DTD MusicXML 4.0 Partwise//EN" "http://www.musicxml.org/dtds/partwise.dtd">
        <score-partwise version="4.0"><part id="voice"><measure number="1">
        <note><voice>1</voice><lyric number="1"><syllabic>begin</syllabic><text>Hel</text></lyric></note>
        <note><voice>1</voice><lyric number="1"><syllabic>end</syllabic><text>lo</text></lyric><lyric number="2"><text>Verse two</text></lyric></note>
        <note><voice>1</voice><lyric number="1"><text>World</text><end-line/></lyric></note>
        <note><voice>1</voice><lyric number="1" print-object="no"><text>Invisible</text></lyric></note>
        </measure></part></score-partwise>
    """.trimIndent()

    @Test
    fun musicXmlAndArchiveRespectLyricStreams() {
        assertEquals("Hello World\nVerse two", score("musicxml", musicXml))
        assertEquals("Hello World\nVerse two", zipped("mxl", "score/words.xml", musicXml))
        assertNull(zipped("mxl", "../words.xml", musicXml))
        assertNull(score("musicxml", musicXml.replace("http://www.musicxml.org/dtds/partwise.dtd", "file:///not-readable.dtd")))
    }

    @Test
    fun museScoreAndMeiReadActualNoteLyrics() {
        val mscx = """<museScore version="3.02"><Score><Staff id="1"><Measure><voice>
            <Chord><Lyrics><syllabic>begin</syllabic><text><b>Hel</b></text></Lyrics></Chord>
            <Chord><Lyrics><syllabic>end</syllabic><text>lo</text></Lyrics></Chord>
            <Chord><Lyrics><text>voice</text></Lyrics></Chord>
            <StaffText><text>not vocal</text></StaffText>
            </voice></Measure></Staff></Score></museScore>"""
        assertEquals("Hello voice", score("mscx", mscx))
        assertEquals("Hello voice", zipped("mscz", "words.mscx", mscx))
        val mei = """<mei xmlns="http://www.music-encoding.org/ns/mei"><meiHead><verse><syl>metadata</syl></verse></meiHead>
            <music><body><mdiv><score><section><measure><staff n="1"><layer n="1">
            <note><verse n="2"><syl wordpos="i">Bon</syl></verse></note>
            <note><verse n="2"><syl wordpos="t">jour</syl></verse></note><note syl="First"/>
            </layer></staff></measure></section></score></mdiv></body></music></mei>"""
        assertEquals("Bonjour\nFirst", score("mei", mei))
    }

    @Test
    fun notationLanguagesReadOnlyExplicitLyrics() {
        val abc = "X:1\nT:Unrelated title\nK:C\nC D E F G A\nw: Hel-lo the~song * _ |\nw: A different verse\n"
        assertEquals("Hello the song\nA different verse", score("abc", abc))
        val lily = """
            \include "never.ly"
            % \lyricmode { ignored }
            motif = \lyricmode { Hel -- lo "bright world" __ \tweak color #red \set stanza = "1." #(+ 1 2) Friend }
        """.trimIndent()
        assertEquals("Hello bright world Friend", score("ily", lily))
        val hum = "!!!OTL:title\n**kern\t**silbe\n4c\tHel-\n4d\t-lo\n4e\tfriend\n*-\t*-\n"
        for (extension in listOf("hum", "kern", "krn")) assertEquals("Hello friend", score(extension, hum))
        assertNull(score("ly", """\include "original.ly" """))
        assertNull(score("krn", "**kern\n4d\n*-\n"))
    }
}
