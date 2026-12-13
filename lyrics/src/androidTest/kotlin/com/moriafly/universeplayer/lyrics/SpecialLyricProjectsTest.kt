package com.moriafly.universeplayer.data.lyrics

import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class SpecialLyricProjectsTest {
    @Test
    fun importsIndependentFoFlcExportAsTimedVl2Syllables() {
        val lyrics = parseLyrics(decode(vl, "vl")!!)
        assertEquals(listOf("First line", "Second line"), lyrics.map { it.text })
        assertEquals(listOf(1000L, 4000L), lyrics.map { it.timeMillis })
        assertEquals(listOf(1000L, 1500L), lyrics.first().words.map { it.timeMillis })
    }

    @Test
    fun importsRhythmicaHspvCp932UnicodeEscapeAndRealTimingArrays() {
        val lyrics = parseLyrics(decode(rlf, "rlf")!!)
        assertEquals("歌Words😀", lyrics.single().text)
        assertEquals(0L, lyrics.single().timeMillis)
        assertEquals(1500L, lyrics.single().endMillis)
        assertEquals(listOf(0L, 450L, 1000L), lyrics.single().words.map { it.timeMillis })
        val bytes = Base64.getDecoder().decode(rlf)
        assertNull(decodeLyricFile(bytes.copyOf(bytes.size - 3), "bad.rlf"))
    }

    @Test
    fun extractsSchematicAnnotationsAndSxfTextWithoutInterpretingCommands() {
        assertEquals("First annotation\nSecond annotation", decode(qsch, "qsch"))
        assertEquals("歌詞", decode(sxf, "sxf"))
        assertNull(decodeLyricFile("not a schematic".encodeToByteArray(), "bad.qsch"))
    }

    private fun decode(base64: String, extension: String): String? =
        decodeLyricFile(Base64.getDecoder().decode(base64), "song.$extension")

    // VL is produced by upstream FoFLC writer; HSPV, QSCH, SXF are original synthetic data fixtures.
    private val vl = "VkwyAIAAAABURVhUQAAAAAAAAAAAAAAAAAAAAAAAAABGAGkAcgBzAHQAIABsAGkAbgBlAAAAUwBlAGMAbwBuAGQAIABsAGkAbgBlAAAAAABTWU5DMAAAAAAAAAAAAAQAZAAAAJYAAAAAAAAABgD//5YAAACQAQAAAQAAAAAA//+QAQAAWAIAAA=="
    private val rlf = "aHNwdgAQAAAEAAAAEAEAAAAAAAAIAAAAAAAAAAAAAAACAAEAAAAAAAEAAAAEAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA+AAAARQAAAAAAAAAAAAAABAABAAAAAAABAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAASQAAAFEAAAAAAAAAAAAAAAQAAQAAAAAABAAAAAEAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAGEAAABmAAAAAAAAAAAAAAAEAAEAAAAAAAEAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABtb2ppdGFuAAAAqlUDAAAAicwAAACqVQYAAABXb3JkcwAAAKpVCwAAABEkRDgzRERFMDAAAACqVQIAAAAKAG1vamlzdQADAAAAdF9qaWthbgABAAAALQAAAGQAAACWAAAAbm9pbgAAAAAA"
    private val qsch = "/9j/26tzY2hlbWF0aWMKIKtjb21wb25lbnQgKDAsMCkgMCAwCiAgq3N5bWJvbCBSCiAgICCrdGV4dCAoMCwwKSAxIDAgMCAweDEwMDAwMDAgLTEgLTEgIklnbm9yZWQgY29tcG9uZW50IrsKICC7CiC7CiCrdGV4dCAoNDAwLC03NTApIDEgNyAxIDB4MTAwMDAwMCAtMSAtMSAiRmlyc3QgYW5ub3RhdGlvbiK7CiCrdGV4dCAoLTEyMDAsLTEzNTApIDEgNyAwIDB4MTAwMDAwMCAtMSAtMSAi77u/Lm9wIrsKIKt0ZXh0ICg0MDAsLTg1MCkgMSA3IDEgMHgxMDAwMDAwIC0xIC0xICJTZWNvbmQgYW5ub3RhdGlvbiK7CrsK"
    private val sxf = "SVNPLTEwMzAzLTIxOwpIRUFERVI7CkZJTEVfREVTQ1JJUFRJT04oKCdTQ0FERUMgbGV2ZWwyIGZlYXR1cmVfbW9kZScpLCAnMjsxJyk7CkVORFNFQzsKREFUQTsKLypTWEYKIzU5MzAgPSB0ZXh0X3N0cmluZ19mZWF0dXJlKCc5JywnOCcsJzEnLFwnicyOjFwnLCcxNTk0JywnMzA4OCcsJzcwJywnNTYwJywnMCcsJzAnLCcwJywnOScsJzEnKQpTWEYqLwpFTkRTRUM7CkVORC1JU08tMTAzMDMtMjE7Cg=="
}
