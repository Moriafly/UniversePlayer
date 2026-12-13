package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BinaryWordLyricsTest {
    @Test fun wordExtractsUnicodeMainStoryAndDoesNotEvaluateField() {
        val source = "唱一段\r\u0013INCLUDETEXT \"https://invalid.example\"\u0014Shown text\u0015\r"
        val doc = blank(4096)
        doc.putShort(0, 0xa5ec.toShort()).putShort(2, 0xc1)
        doc.putShort(32, 14).putShort(62, 22).putInt(76, source.length)
        doc.putShort(152, 34).putInt(418, 0).putInt(422, 21)
        doc.position(512)
        doc.put(source.toByteArray(Charsets.UTF_16LE))
        val table = blank(4096)
        table.put(2).putInt(16).putInt(0).putInt(source.length).putShort(0).putInt(512).putShort(0)
        val bytes = ole("WordDocument", "0Table", doc.array(), table.array())
        assertEquals("唱一段\nShown text", readBinaryWordLyrics(bytes))
        assertNull(readBinaryWordLyrics(bytes.copyOf(700)))
        doc.putShort(10, 0x0100)
        assertNull(readBinaryWordLyrics(ole("WordDocument", "0Table", doc.array(), table.array())))
    }

    @Test fun vbaOnlyReadsExplicitLiteralLyrics() {
        val module = "Attribute VB_Name = \"Module1\"\r\nPrivate Const Lyrics As String = \"A \"\"phrase\"\"\"\r\nLyricLine1 = \"next line\"\r\nMsgBox \"must not extract\"\r\nLyrics = \"not\" & \" static\""
        val dir = blank(80)
        val name = "Module1"
        val unicode = name.toByteArray(Charsets.UTF_16LE)
        dir.putShort(0x1a).putInt(name.length).put(name.encodeToByteArray())
            .putShort(0x32).putInt(unicode.size).put(unicode)
            .putShort(0x1c).putInt(0).putShort(0x48).putInt(0)
            .putShort(0x31).putInt(4).putInt(3)
        val payload = byteArrayOf(9, 8, 7) + packedVba(module.encodeToByteArray())
        val bytes = miniOle(packedVba(dir.array().copyOf(dir.position())), payload)
        assertEquals("A \"phrase\"\nnext line", readStaticVbaLyrics(bytes))
        assertNull(readStaticVbaLyrics(bytes.copyOf(800)))
    }

    private fun packedVba(data: ByteArray): ByteArray {
        val compressed = ByteArray(data.size + (data.size + 7) / 8)
        var pos = 0
        for (group in data.asList().chunked(8)) {
            compressed[pos++] = 0 // All literal tokens.
            for (byte in group) compressed[pos++] = byte
        }
        return blank(compressed.size + 3).put(1)
            .putShort((0xb000 or (compressed.size - 1)).toShort()).put(compressed).array()
    }

    private fun miniOle(dir: ByteArray, module: ByteArray): ByteArray {
        val bytes = blank(5 * 512)
        bytes.putInt(0, 0xe011cfd0.toInt()).putInt(4, 0xe11ab1a1.toInt())
        bytes.putShort(26, 3).putShort(28, 0xfffe.toShort()).putShort(30, 9).putShort(32, 6)
        bytes.putInt(44, 1).putInt(48, 1).putInt(56, 4096).putInt(60, 2).putInt(64, 1).putInt(68, -2)
        repeat(109) { bytes.putInt(76 + it * 4, if (it == 0) 0 else -1) }
        repeat(128) { bytes.putInt(512 + it * 4, -1).putInt(1536 + it * 4, -1) }
        bytes.putInt(512, -3).putInt(516, -2).putInt(520, -2).putInt(524, -2)
        fun entry(id: Int, name: String, type: Byte, start: Int, size: Int, right: Int, child: Int) {
            val pos = 1024 + id * 128
            val text = (name + "\u0000").toByteArray(Charsets.UTF_16LE)
            bytes.position(pos)
            bytes.put(text)
            bytes.putShort(pos + 64, text.size.toShort()).put(pos + 66, type)
            bytes.putInt(pos + 68, -1).putInt(pos + 72, right).putInt(pos + 76, child)
            bytes.putInt(pos + 116, start).putInt(pos + 120, size)
        }
        val dirBlocks = (dir.size + 63) / 64
        val moduleBlocks = (module.size + 63) / 64
        for ((first, blocks) in listOf(0 to dirBlocks, dirBlocks to moduleBlocks)) {
            repeat(blocks) { bytes.putInt(1536 + (first + it) * 4, if (it + 1 == blocks) -2 else first + it + 1) }
        }
        entry(0, "Root Entry", 5, 3, 512, -1, 1)
        entry(1, "VBA", 1, -2, 0, -1, 2)
        entry(2, "dir", 2, 0, dir.size, 3, -1)
        entry(3, "Module1", 2, dirBlocks, module.size, -1, -1)
        bytes.position(2048)
        bytes.put(dir)
        bytes.position(2048 + dirBlocks * 64)
        bytes.put(module)
        return bytes.array()
    }

    private fun blank(length: Int): ByteBuffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)

    private fun ole(name1: String, name2: String, a: ByteArray, b: ByteArray): ByteArray {
        val bytes = blank(19 * 512)
        bytes.putInt(0, 0xe011cfd0.toInt()).putInt(4, 0xe11ab1a1.toInt())
        bytes.putShort(26, 3).putShort(28, 0xfffe.toShort()).putShort(30, 9).putShort(32, 6)
        bytes.putInt(44, 1).putInt(48, 1).putInt(56, 4096).putInt(60, -2).putInt(68, -2)
        repeat(109) { bytes.putInt(76 + it * 4, if (it == 0) 0 else -1) }
        repeat(128) { bytes.putInt(512 + it * 4, -1) }
        bytes.putInt(512, -3).putInt(516, -2)
        for (start in listOf(2, 10)) repeat(8) { bytes.putInt(512 + (start + it) * 4, if (it == 7) -2 else start + it + 1) }
        fun entry(id: Int, name: String, type: Byte, start: Int, size: Int, right: Int, child: Int) {
            val pos = 1024 + id * 128
            val text = (name + "\u0000").toByteArray(Charsets.UTF_16LE)
            bytes.position(pos)
            bytes.put(text)
            bytes.putShort(pos + 64, text.size.toShort()).put(pos + 66, type)
            bytes.putInt(pos + 68, -1).putInt(pos + 72, right).putInt(pos + 76, child)
            bytes.putInt(pos + 116, start).putInt(pos + 120, size)
        }
        entry(0, "Root Entry", 5, -2, 0, -1, 1)
        entry(1, name1, 2, 2, 4096, 2, -1)
        entry(2, name2, 2, 10, 4096, -1, -1)
        bytes.position(3 * 512)
        bytes.put(a).put(b)
        return bytes.array()
    }
}
