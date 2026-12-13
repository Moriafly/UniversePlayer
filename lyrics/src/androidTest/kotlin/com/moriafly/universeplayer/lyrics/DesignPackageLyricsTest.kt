package com.moriafly.universeplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DesignPackageLyricsTest {
    @Test
    fun figRawAndZstdCanvasesUseOnlyLiveTextNodeContent() {
        withFile("fig") { file ->
            file.writeBytes(Base64.getDecoder().decode(rawKiwi))
            assertEquals("[00:01.00]Figma 歌词", decodeDesignPackageLyrics(file, "fig"))
        }
        withFile("fig") { file ->
            zip(file, mapOf("canvas.fig" to Base64.getDecoder().decode(zstdKiwi)))
            assertEquals("[00:01.00]Figma 歌词", decodeDesignPackageLyrics(file, "fig"))
        }
        withFile("fig") { file ->
            file.writeBytes(Base64.getDecoder().decode(rawKiwi).dropLast(4).toByteArray())
            assertNull(decodeDesignPackageLyrics(file, "fig"))
        }
    }

    @Test
    fun sketchUsesReferencedPageLayersAndIgnoresDecorations() {
        withFile("sketch") { file ->
            zip(file, mapOf(
                "document.json" to """{"pages":[{"_ref":"pages/second"},{"_ref":"pages/first.json"}]}""".encodeToByteArray(),
                "pages/first.json" to """{"_class":"page","layers":[{"_class":"bitmap","name":"Ignored","attributedString":{"string":"decorative"}},{"attributedString":{"string":"[00:03.00]Second"},"_class":"text"}]}""".encodeToByteArray(),
                "pages/second.json" to """{"_class":"page","layers":[{"_class":"group","layers":[{"_class":"text","attributedString":{"string":"[00:02.00]First"}}]}]}""".encodeToByteArray(),
                "pages/unreferenced.json" to """{"_class":"page","layers":[{"_class":"text","attributedString":{"string":"unreferenced"}}]}""".encodeToByteArray(),
            ))
            assertEquals("[00:02.00]First\n[00:03.00]Second", decodeDesignPackageLyrics(file, "sketch"))
        }
        withFile("sketch") { file ->
            zip(file, mapOf("document.json" to """{"pages":[{"_ref":"../not-a-page"}]}""".encodeToByteArray()))
            assertNull(decodeDesignPackageLyrics(file, "sketch"))
        }
    }

    private fun withFile(extension: String, test: (File) -> Unit) {
        val file = File.createTempFile("design-lyrics-", ".$extension")
        try { test(file) } finally { file.delete() }
    }

    private fun zip(file: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(file.outputStream()).use { stream ->
            for ((name, value) in entries) {
                stream.putNextEntry(ZipEntry(name))
                stream.write(value)
                stream.closeEntry()
            }
        }
    }

    // Authored native Kiwi schema and message: vector decoy + removed text + live text.
    private val rawKiwi = "ZmlnLWtpd2lqAAAAegAAAD2NwQrCMBBEJzF6EX+kf1HSxYutEhbxutTFnGppctC/twnUuezAzNvZD++n8ndWwAby3A7nC2EV04PXcyr5LUoqBR+oZepKHKi/3qs1rJ/cSRZYM0ZZZMy6JBxhCuqjTC+F3c31h4XNdQwub5hD02tKUmpm+jMJB+N+SAAAAGNhZmJgYdBi9MsvUUhUKEmtKFHISaxMLWJgYGBiZOHVYnRJzUktSU0B8RlA/GgDAysDQz0Dg1i3zPTcRIVna3terO8FSjMAAA=="
    private val zstdKiwi = "ZmlnLWtpd2lqAAAAegAAAD2NwQrCMBBEJzF6EX+kf1HSxYutEhbxutTFnGppctC/twnUuezAzNvZD++n8ndWwAby3A7nC2EV04PXcyr5LUoqBR+oZepKHKi/3qs1rJ/cSRZYM0ZZZMy6JBxhCuqjTC+F3c31h4XNdQwub5hD02tKUmpm+jMJB+N+VAAAACi1L/0gS1kCAAQDAgAEACoBTm90IGEgdGV4dCBsYXllcgAAAAIBBA0qAURlbGV0ZWQAAAACAAQNKgFbMDA6MDEuMDBdRmlnbWEg5q2M6K+NAAAAAA=="
}
