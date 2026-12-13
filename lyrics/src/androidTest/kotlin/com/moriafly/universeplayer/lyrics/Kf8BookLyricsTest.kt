package com.moriafly.universeplayer.lyrics

import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Kf8BookLyricsTest {
    @Test fun assemblesBilingualStandaloneKf8InReadingOrder() {
        val book = extractKf8LyricMarkup(fixture())!!
        assertEquals("UTF-8", book.charset)
        assertEquals(3, book.parts.size)
        val html = book.parts.joinToString("\n") { it.toString(Charsets.UTF_8) }
        assertTrue(html.contains("Moonlit first verse"))
        assertTrue(html.contains("清晨歌声"))
        assertTrue(html.indexOf("Moonlit first verse") < html.indexOf("清晨歌声"))
        assertTrue(!html.contains("style-only"))
    }

    @Test fun rejectsEncryptedWrongVersionAndTruncatedBooks() {
        val bytes = fixture()
        val first = (0..3).fold(0) { value, i -> (value shl 8) or (bytes[78 + i].toInt() and 255) }
        assertNull(extractKf8LyricMarkup(bytes.copyOf().also { it[first + 13] = 1 }))
        assertNull(extractKf8LyricMarkup(bytes.copyOf().also { it[first + 39] = 6 }))
        assertNull(extractKf8LyricMarkup(bytes.copyOf(1000)))
    }

    private fun fixture(): ByteArray = GZIPInputStream(Base64.getDecoder().decode(nativeAz3).inputStream())
        .use { it.readBytes() }

    // Genuine version-8 PalmDOC/FDST/INDX Calibre 8.15.0 output from authored bilingual XHTML.
    private val nativeAz3 =
        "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" +
        "ZnkRu/Bcy86zz37Z/V+QiM2D6i8AAA=="
}
