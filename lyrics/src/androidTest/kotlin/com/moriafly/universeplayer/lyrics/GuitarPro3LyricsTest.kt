package com.moriafly.universeplayer.lyrics

import java.io.File
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuitarPro3LyricsTest {
    @Test
    fun importsNativeBeatTextFromNamedVocalTrack() {
        val bytes = fixture(VOCALS)
        assertEquals("Moonlit road\nTake me home", decodeLyricFile(bytes, "vocal.gp3"))
        val source = File.createTempFile("vocal", ".gp3")
        try {
            source.writeBytes(bytes)
            assertEquals("Moonlit road\nTake me home", decodeAdditionalLyricDocument(source, "vocal.gp3"))
        } finally {
            source.delete()
        }
    }

    @Test
    fun ignoresInstrumentalAnnotationsUnlessExplicitlyTagged() {
        assertNull(decodeLyricFile(fixture(ANNOTATIONS), "guitar.gp3"))
        assertEquals("Moonlit road", decodeLyricFile(fixture(EXPLICIT), "explicit.gp3"))
        val bytes = fixture(VOCALS)
        assertNull(decodeLyricFile(bytes.copyOf(bytes.size - 5), "broken.gp3"))
    }

    private fun fixture(value: String): ByteArray =
        GZIPInputStream(Base64.getDecoder().decode(value).inputStream()).use { it.readBytes() }

    companion object {
        // Original two-beat melodies with textual examples, written with PyGuitarPro's GP3 writer.
        private const val VOCALS =
            "H4sIAAAAAAACA5Nw83T28HQNUnAP9QxxDFIICPJXKDPWMzBgAANGIgkwqIDSkkDMy0Ef9n8goJddo+4fdT8xbEYoZmZhYeDySU1MUSjLT07MYcAL2IDYAYitgdgciI2AWBeINRhQDWUCYgmo2H8on4WBF0jy+Obn5+VkligU5SemOCgwMEGFQxKzUxVyUxUy8nNTQcIgnQDPinjm9wMAAA=="
        private const val ANNOTATIONS =
            "H4sIAAAAAAACA5Nw83T28HQNUnAP9QxxDFIICPJXKDPWMzBgAANGIgkwqIDSkkDMy0Ef9n8goJddo+4fdT8xbEYoZmZhYeB3zUlNLinKTFZwL80sSSxiwAXYgNgBiK2B2ByIjYBYF4g1GFANZQJiCajYfyifhYELSHKGFqcqFKSmJOY4KDAwsTBwA8W4gvNz8hWSilITs0GCIE0AmcctQ/IDAAA="
        private const val EXPLICIT =
            "H4sIAAAAAAACA5Nw83T28HQNUnAP9QxxDFIICPJXKDPWMzBgAANGIgkwqIDSkkDMy0Ef9n8goJddo+4fdT8xbEYoZmZhYeB3zUlNLinKTFZwL80sSSxiwAXYgNgBiK2B2ByIjYBYF4g1GFANZQJiCajYfyifhYELSHKGFqcqFKSmJOY4KDAwsTCIAsVEfCqBdhdbKfjm5+flZJYoFOUnpoCkQdoBV48qZ/wDAAA="
    }
}
