package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiskImageLyricsTest {
    @Test
    fun decodesHfsCatalogDataForkOnRawAndPartitionedDisks() {
        val hfs = hfsVolume()
        val expected = "[00:01.20]第一行\n"
        assertEquals(expected, decodeDiskImageLyrics(MemoryDisk(hfs), "album.img"))
        val mbr = ByteArray(512 + hfs.size)
        mbr[450] = 0xaf.toByte()
        mbr[510] = 0x55
        mbr[511] = 0xaa.toByte()
        ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN).putInt(454, 1).putInt(458, hfs.size / 512)
        hfs.copyInto(mbr, 512)
        assertEquals(expected, decodeDiskImageLyrics(MemoryDisk(mbr), "album.img"))
        val gpt = protectedGpt(hfs)
        assertEquals(expected, decodeDiskImageLyrics(MemoryDisk(gpt), "album.img"))
        gpt[512 + 16] = (gpt[512 + 16].toInt() xor 1).toByte()
        assertNull(decodeDiskImageLyrics(MemoryDisk(gpt), "album.img"))
    }

    @Test
    fun acceptsClassicVhdUnderItsVpcName() {
        val raw = hfsVolume()
        val footer = ByteBuffer.allocate(512).apply {
            put("conectix".encodeToByteArray())
            putInt(8, 2)
            putInt(12, 0x00010000)
            putLong(16, -1L)
            putLong(40, raw.size.toLong())
            putLong(48, raw.size.toLong())
            putInt(60, 2)
            putInt(64, array().sumOf { it.toInt() and 255 }.inv())
        }.array()
        assertEquals("[00:01.20]第一行\n", decodeDiskImageLyrics(MemoryDisk(raw + footer), "song.vpc"))
        assertNull(decodeDiskImageLyrics(MemoryDisk(raw), "song.vpc"))
    }

    @Test
    fun choosesTheMatchingSongAndDoesNotReadIrrelevantFiles() {
        val visitor = DiskLyricChoice("chorus")
        visitor.visit("readme.txt", 300) { error("Read a non-lyric file") }
        visitor.visit("other.lrc", 28) { "[00:01.00]Other".toByteArray() }
        visitor.visit("lyrics/lyrics.txt", 7) { "generic".toByteArray() }
        visitor.visit("in/chorus.lrc", 28) { "[00:01.00]Right song".toByteArray() }
        assertEquals("[00:01.00]Right song", visitor.result)
    }

    private fun hfsVolume(): ByteArray {
        val disk = ByteBuffer.allocate(64 * 512)
        disk.putShort(1024, 0x482b).putShort(1026, 4).putInt(1064, 512).putInt(1068, 64)
        disk.putLong(1024 + 272, 1024).putInt(1024 + 284, 2)
            .putInt(1024 + 288, 6).putInt(1024 + 292, 2)
        val head = 6 * 512
        disk.put(head + 8, 1).putInt(head + 20, 1).putInt(head + 24, 1).putInt(head + 28, 1)
            .putShort(head + 32, 512).putInt(head + 36, 2)
        val leaf = 7 * 512
        disk.put(leaf + 8, (-1).toByte()).putShort(leaf + 10, 1)
        val file = "song.lrc"
        val keyLength = 6 + file.length * 2
        val entry = leaf + 14
        disk.putShort(entry, keyLength.toShort()).putInt(entry + 2, 2).putShort(entry + 6, file.length.toShort())
        for ((i, c) in file.withIndex()) disk.putChar(entry + 8 + 2 * i, c)
        val body = entry + 2 + keyLength
        disk.putShort(body, 2).putShort(body + 42, 0x81a4.toShort())
        val contents = "[00:01.20]第一行\n".toByteArray()
        disk.putLong(body + 88, contents.size.toLong()).putInt(body + 100, 1)
            .putInt(body + 104, 15).putInt(body + 108, 1)
        disk.putShort(leaf + 510, 14).putShort(leaf + 508, (body - leaf + 248).toShort())
        contents.copyInto(disk.array(), 15 * 512)
        return disk.array()
    }

    private fun protectedGpt(hfs: ByteArray): ByteArray {
        val data = ByteArray(512 * 128)
        val le = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        data[450] = 0xee.toByte()
        data[510] = 0x55
        data[511] = 0xaa.toByte()
        "EFI PART".toByteArray().copyInto(data, 512)
        le.putInt(520, 0x10000).putInt(524, 92).putLong(536, 1).putLong(544, 127)
            .putLong(552, 8).putLong(560, 126).putLong(584, 2).putInt(592, 4).putInt(596, 128)
        le.putLong(1024, 12345).putLong(1024 + 32, 16).putLong(1024 + 40, 16 + hfs.size / 512L - 1)
        le.putInt(600, CRC32().apply { update(data, 1024, 512) }.value.toInt())
        le.putInt(528, CRC32().apply { update(data, 512, 92) }.value.toInt())
        hfs.copyInto(data, 16 * 512)
        return data
    }

    private class MemoryDisk(private val content: ByteArray) : LyricDisk {
        override val size = content.size.toLong()
        override fun read(offset: Long, count: Int): ByteArray? =
            if (containsRange(size, offset, count.toLong())) content.copyOfRange(offset.toInt(), offset.toInt() + count) else null
    }
}
