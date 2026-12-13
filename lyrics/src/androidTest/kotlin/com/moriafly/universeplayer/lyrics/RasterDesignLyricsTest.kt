package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RasterDesignLyricsTest {
    @Test fun photoshopExtractsOnlyNativeTextLayerContents() {
        val text = "First line\r夜雨"
        val descriptor = bytes(0, 0) + "TxLr".encodeToByteArray() + bytes(1) + bytes(0) + "Txt TEXT".encodeToByteArray() + unicode(text)
        val psd = psd(descriptor)
        assertEquals("First line\n夜雨", decodeRasterDesignLyrics(psd, "psd"))
        assertNull(decodeRasterDesignLyrics(psd.dropLast(1).toByteArray(), "psd"))
    }

    @Test fun photoshopReadsUtf16EngineDataWhenDescriptorTextIsAbsent() {
        val payload = "/Editor << /Text (".encodeToByteArray() +
            byteArrayOf(0xfe.toByte(), 0xff.toByte()) + "Engine 夜雨".toByteArray(Charsets.UTF_16BE) +
            ") >>".encodeToByteArray()
        val key = "EngineData".encodeToByteArray()
        val descriptor = bytes(0, 0) + "TxLr".encodeToByteArray() + bytes(1) + sized(key) +
            "tdta".encodeToByteArray() + sized(payload)
        assertEquals("Engine 夜雨", decodeRasterDesignLyrics(psd(descriptor), "psd"))
    }

    private fun psd(descriptor: ByteArray): ByteArray {
        val tysh = shorts(1) + ByteArray(48) + shorts(50) + bytes(16) + descriptor
        val extra = bytes(0, 0) + byteArrayOf(3) + "not".encodeToByteArray() +
            "8BIMTySh".encodeToByteArray() + sized(tysh)
        val layer = ByteArray(16) + shorts(0) + "8BIMnorm".encodeToByteArray() + ByteArray(4) + sized(extra)
        val header = "8BPS".encodeToByteArray() + shorts(1) + ByteArray(20) + bytes(0, 0)
        return header + sized(sized(shorts(1) + layer))
    }

    @Test fun gimpReadsStyledAndPlainTextParasitesWithoutLayerNames() {
        val xcf = xcf("(text \"A plain lyric\")", "(markup \"<markup>Once &amp; <b>again</b>\\n下一行</markup>\")")
        assertEquals("A plain lyric\nOnce & again\n下一行", decodeRasterDesignLyrics(xcf, "xcf"))
        assertNull(decodeRasterDesignLyrics(xcf("(markup \"<!DOCTYPE disallowed><markup>no</markup>\")"), "xcf"))
    }

    private fun xcf(vararg configs: String): ByteArray {
        val header = "gimp xcf v019\u0000".encodeToByteArray() + bytes(64, 64, 0, 150, 0, 0)
        val layers = configs.map { config ->
            val parasite = string("ignored") + bytes(0) + sized("Not lyrics".encodeToByteArray()) +
                string("gimp-text-layer") + bytes(1) + sized((config + "\u0000").encodeToByteArray())
            bytes(64, 64, 1) + string("Not the layer title") + bytes(21) + sized(parasite) + bytes(0, 0) + ByteArray(16)
        }
        var offset = header.size + (configs.size + 2) * 8
        val pointers = layers.map { layer ->
            ByteBuffer.allocate(8).putLong(offset.toLong()).array().also { offset += layer.size }
        }
        return header + pointers.fold(byteArrayOf()) { a, b -> a + b } + ByteArray(16) + layers.fold(byteArrayOf()) { a, b -> a + b }
    }

    private fun bytes(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()
    private fun shorts(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 2).apply { values.forEach { putShort(it.toShort()) } }.array()
    private fun sized(data: ByteArray) = bytes(data.size) + data
    private fun string(s: String) = sized((s + "\u0000").encodeToByteArray())
    private fun unicode(s: String) = bytes(s.length) + s.toByteArray(Charsets.UTF_16BE)
}
