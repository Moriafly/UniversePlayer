package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FinaleScoreLyricsTest {
    @Test fun extractsExplicitFinaleTextWithoutGeneralTextBlocks() {
        val xml = """<finale xmlns="http://www.makemusic.com/2012/finale"><texts>
            <verse number="1">^fontid(1)^size(12)^nfx(0)Visible lyric</verse>
            <chorus number="1">Another line</chorus><section number="1">Third</section>
            <blockText number="1">Not lyrics</blockText>
            </texts></finale>"""
        assertEquals("Visible lyric\nAnother line\nThird", decodeFinaleScoreLyrics(score(xml)))
        assertNull(decodeFinaleScoreLyrics(score("<wrong/>")))
    }
    private fun score(xml: String): ByteArray {
        val dat = ByteArrayOutputStream().also { dest -> GZIPOutputStream(dest).use { it.write(xml.toByteArray()) } }.toByteArray()
        var word = 0x28006D45L
        for (i in dat.indices) {
            word = (word * 0x41C64E6DL + 0x3039L) and 0xFFFFFFFFL
            val high = (word / 65536).toInt()
            dat[i] = ((dat[i].toInt() and 255) xor ((high + high / 255) and 255)).toByte()
        }
        return ByteArrayOutputStream().also { dest ->
            ZipOutputStream(dest).use { zip ->
                zip.putNextEntry(ZipEntry("score.dat")); zip.write(dat); zip.closeEntry()
            }
        }.toByteArray()
    }
}
