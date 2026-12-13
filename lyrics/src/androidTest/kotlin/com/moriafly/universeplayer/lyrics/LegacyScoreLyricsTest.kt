package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LegacyScoreLyricsTest {
    @Test fun scoreGpifTrackLyricAndZip() {
        val xml = """<?xml version="1.0"?><GPIF><Score><Title>Credits</Title></Score><Tracks><Track id="0"><Lyrics><Line><Offset>3</Offset><Text><![CDATA[First+line [ignored]
            第二行]]></Text></Line></Lyrics></Track></Tracks></GPIF>""".toByteArray()
        val song = "First line\n第二行"
        assertEquals(song, decodeLegacyScoreLyrics(xml, "gpif"))
        assertEquals(song, decodeLegacyScoreLyrics(zip("Content/score.gpif", xml), "gp"))
        assertNull(decodeLegacyScoreLyrics(zip("unused/score.gpif", xml), "gp"))
        val dtd = """<!DOCTYPE GPIF [<!ENTITY secret SYSTEM "file:///unused">]><GPIF><Tracks/></GPIF>""".toByteArray()
        assertNull(decodeLegacyScoreLyrics(dtd, "gpif"))
    }

    @Test fun scoreGpifUsesMasterBarVoiceReferencesNotStorageOrder() {
        val xml = """<GPIF><MasterBars><MasterBar><Bars>10</Bars></MasterBar></MasterBars>
            <Bars><Bar id="10"><Voices>30</Voices></Bar></Bars>
            <Voices><Voice id="30"><Beats>2 1</Beats></Voice></Voices>
            <Beats><Beat id="1"><Lyrics><Line>line</Line></Lyrics></Beat>
            <Beat id="2"><Lyrics><Line>First</Line></Lyrics></Beat></Beats></GPIF>"""
        assertEquals("First line", decodeLegacyScoreLyrics(xml.toByteArray(), "gpif"))
    }

    @Test fun binaryGuitarProDedicatedLyricsOnly() {
        for (version in listOf(4, 5)) {
            val out = ByteArrayOutputStream()
            val header = "FICHIER GUITAR PRO v$version.00".toByteArray()
            out.write(header.size)
            out.write(header.copyOf(30))
            repeat(if (version == 4) 8 else 9) { out.i32(1); out.write(0) }
            out.i32(1); out.i32(8); out.write(7); out.write("Nottext".toByteArray())
            if (version == 4) out.write(0)
            out.i32(1)
            val verse = "A [comment] rose\nAnother line".toByteArray()
            repeat(5) { n -> out.i32(1); if (n == 0) { out.i32(verse.size); out.write(verse) } else out.i32(0) }
            val data = out.toByteArray()
            assertEquals("A rose\nAnother line", decodeLegacyScoreLyrics(data, "gp$version"))
            assertNull(decodeLegacyScoreLyrics(data.copyOf(data.size - 1), "gp$version"))
        }
    }

    @Test fun noteWorthyDoesNotReadLyricsCredits() {
        val data = """
            !NoteWorthyComposer(2.75)
            |SongInfo|Title:"Not a lyric"|Lyricist:"Nor this"
            |AddStaff|Name:"Voice"
            |Lyric1|Text:"One line\r\nTwo \"quoted\" lines\r\n"
            |Note|Dur:4th|Pos:-1
            !NoteWorthyComposer-End
        """.trimIndent().toByteArray()
        assertEquals("One line\nTwo \"quoted\" lines", decodeLegacyScoreLyrics(data, "nwctxt"))
    }

    @Test fun capellaAndMuseDataKeepVerseAndJoinSyllables() {
        val xml = """<score xmlns="http://www.capella.de/CapXML/5.4"><systems><system><staves><staff layout="sop"><voices><voice><noteObjects>
            <chord><lyric><verse i="0" hyphen="true">Can</verse><verse i="1">Other</verse></lyric></chord>
            <chord><lyric><verse i="0">tus</verse><verse i="1">verse</verse></lyric></chord>
            </noteObjects></voice></voices></staff></staves></system></systems></score>"""
        assertEquals("Cantus\nOther verse", decodeLegacyScoreLyrics(zip("score.xml", xml.toByteArray()), "capx"))
        val score = "\$ Q:4 K:0 T:4/4\n" +
            "C4   004".padEnd(43) + "Can-|Other\n" +
            "D4   004".padEnd(43) + "tus|verse\n/END\n"
        assertEquals("Cantus\nOther verse", decodeLegacyScoreLyrics(score.toByteArray(), "musedata"))
    }

    private fun zip(name: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip -> zip.putNextEntry(ZipEntry(name)); zip.write(payload); zip.closeEntry() }
    }.toByteArray()
    private fun ByteArrayOutputStream.i32(value: Int) = repeat(4) { write(value ushr (8 * it) and 255) }
}
