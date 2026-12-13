package com.moriafly.universeplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GenericMarkupLyricsTest {
    @Test fun richTextUsesRenderedTextDestinationsOnly() {
        val source = """{\rtf1\ansi\ansicpg1252\uc1{\fonttbl{\f0 Arial;}}Caf\'e9 \u20320?\u22909?\par {\v hidden}Tonight}"""
        assertEquals("Café 你好\nTonight", decodeLyricFile(source.encodeToByteArray(), "lyrics.rtf"))
        assertNull(decodeLyricFile("""{\rtf1 unclosed""".encodeToByteArray(), "lyrics.rtf"))
    }

    @Test fun svgAndXmlDoNotReadFilesOrHarvestUnrelatedMetadata() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><title>Ignored</title><defs><text>Ignored</text></defs><text>A <tspan>verse</tspan></text><image href="file:///do-not-read"/></svg>"""
        assertEquals("A verse", decodeLyricFile(svg.encodeToByteArray(), "lyrics.svg"))
        val xml = """<song><title>Ignored</title><lyrics><verse><lines>First<br/>Second</lines></verse></lyrics></song>"""
        assertEquals("First\nSecond", decodeLyricFile(xml.encodeToByteArray(), "lyrics.xml"))
        assertNull(decodeLyricFile("""<!DOCTYPE lyric [<!ENTITY x SYSTEM "file:///do-not-read">]><lyric>&x;</lyric>""".encodeToByteArray(), "lyrics.xml"))
        assertNull(decodeLyricFile("<book><chapter>Not lyric text</chapter></book>".encodeToByteArray(), "lyrics.xml"))
    }
}
