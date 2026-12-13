package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32C
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VhdLyricDiskTest {
    @Test fun fixedVhdMapsOnlyPayloadAndVerifiesFooter() {
        val raw = ByteArray(1536)
        raw[1023] = 7
        writeVhdFooter(raw, 1024, 1024, 2, -1)
        val disk = openVhdLyricDisk(testDisk(raw), "vhd")!!
        assertEquals(1024L, disk.size)
        assertArrayEquals(byteArrayOf(0, 7), disk.read(1022, 2))
        assertNull(disk.read(1023, 2))
        raw[1024 + 67] = (raw[1024 + 67].toInt() xor 1).toByte()
        assertNull(openVhdLyricDisk(testDisk(raw), "vhd"))
    }

    @Test fun dynamicVhdUsesIndividualSectorBitmapAndSparseBat() {
        val raw = ByteArray(7680)
        val be = ByteBuffer.wrap(raw)
        val footer = raw.size - 512
        writeVhdFooter(raw, footer, 8192, 3, 512)
        putText(raw, 512, "cxsparse")
        be.putLong(520, -1).putLong(528, 1536).putInt(536, 0x10000).putInt(540, 2).putInt(544, 4096)
        checksumVhd(raw, 512, 1024, 36)
        be.putInt(1536, 4).putInt(1540, -1)
        raw[2048] = 0x81.toByte()
        raw[2560 + 511] = 11
        raw[2560 + 512] = 12 // Absent in bitmap, must not be exposed.
        raw[2560 + 4095] = 13
        val disk = openVhdLyricDisk(testDisk(raw), ".VHD")!!
        assertArrayEquals(byteArrayOf(11, 0), disk.read(511, 2))
        assertArrayEquals(byteArrayOf(13, 0), disk.read(4095, 2))
        be.putInt(1540, 4) // Duplicate allocation.
        assertNull(openVhdLyricDisk(testDisk(raw), "vhd"))
        writeVhdFooter(raw, footer, 8192, 4, 512)
        assertNull(openVhdLyricDisk(testDisk(raw), "vhd"))
    }

    @Test fun vhdxReadsFixedAndSparsePayloadAndRecoversFromBadPrimaryHeader() {
        for (fixed in listOf(false, true)) {
            val raw = vhdx(fixed)
            val disk = openVhdLyricDisk(testDisk(raw), "vhdx")!!
            assertEquals(2L * mb, disk.size)
            assertArrayEquals(byteArrayOf(17, if (fixed) 18 else 0), disk.read(mb.toLong() - 1, 2))
            assertNull(disk.read(-1, 1))
            raw[131_072] = 0 // corrupt higher-sequence header
            assertNotNull(openVhdLyricDisk(testDisk(raw), "vhdx"))
            raw[65_536] = 0 // corrupt both copies
            assertNull(openVhdLyricDisk(testDisk(raw), "vhdx"))
        }
    }

    @Test fun vhdxRejectsLogReplayDifferencingAndMetadataOverlap() {
        val dirty = vhdx(false)
        dirty[131_072 + 48] = 1
        checksumVhdx(dirty, 131_072, 4096)
        assertNull(openVhdLyricDisk(testDisk(dirty), "vhdx"))
        val child = vhdx(false)
        ByteBuffer.wrap(child).order(ByteOrder.LITTLE_ENDIAN).putInt(3 * mb + 65536 + 4, 2)
        assertNull(openVhdLyricDisk(testDisk(child), "vhdx"))
        val overlap = vhdx(false)
        ByteBuffer.wrap(overlap).order(ByteOrder.LITTLE_ENDIAN).putLong(2 * mb, (3 * mb + 6).toLong())
        assertNull(openVhdLyricDisk(testDisk(overlap), "vhdx"))
    }

    private val mb = 1_048_576
    private fun testDisk(raw: ByteArray) = object : LyricDisk {
        override val size: Long = raw.size.toLong()
        override fun read(offset: Long, count: Int): ByteArray? =
            if (offset >= 0 && count >= 0 && offset <= size - count) raw.copyOfRange(offset.toInt(), offset.toInt() + count) else null
    }

    private fun putText(bytes: ByteArray, offset: Int, name: String) = name.encodeToByteArray().copyInto(bytes, offset)

    private fun writeVhdFooter(raw: ByteArray, p: Int, length: Long, type: Int, header: Long) {
        val be = ByteBuffer.wrap(raw)
        putText(raw, p, "conectix")
        be.putInt(p + 8, 2).putInt(p + 12, 0x10000).putLong(p + 16, header)
            .putLong(p + 40, length).putLong(p + 48, length).putInt(p + 60, type)
        checksumVhd(raw, p, 512, 64)
    }

    private fun checksumVhd(raw: ByteArray, base: Int, size: Int, field: Int) {
        ByteBuffer.wrap(raw).putInt(base + field, 0)
        var sum = 0
        for (p in base until base + size) sum += raw[p].toInt() and 255
        ByteBuffer.wrap(raw).putInt(base + field, sum.inv())
    }

    private fun checksumVhdx(raw: ByteArray, base: Int, size: Int) {
        val out = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(base + 4, 0)
        val crc = CRC32C()
        crc.update(raw, base, size)
        out.putInt(base + 4, crc.value.toInt())
    }

    private fun guid(raw: ByteArray, at: Int, value: String) {
        val uuid = java.util.UUID.fromString(value)
        val little = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val msb = uuid.mostSignificantBits
        little.putInt(at, (msb ushr 32).toInt()).putShort(at + 4, (msb ushr 16).toShort()).putShort(at + 6, msb.toShort())
        ByteBuffer.wrap(raw).putLong(at + 8, uuid.leastSignificantBits)
    }

    private fun vhdx(fixed: Boolean): ByteArray {
        val raw = ByteArray(if (fixed) 6 * mb else 5 * mb)
        val out = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        putText(raw, 0, "vhdxfile")
        for ((i, header) in listOf(65_536, 131_072).withIndex()) {
            putText(raw, header, "head")
            out.putLong(header + 8, (i + 1).toLong()).putShort(header + 66, 1)
                .putInt(header + 68, mb).putLong(header + 72, mb.toLong())
            checksumVhdx(raw, header, 4096)
        }
        for (region in listOf(196_608, 262_144)) {
            putText(raw, region, "regi")
            out.putInt(region + 8, 2)
            guid(raw, region + 16, "2DC27766-F623-4200-9D64-115E9BFD4A08")
            out.putLong(region + 32, 2L * mb).putInt(region + 40, mb).putInt(region + 44, 1)
            guid(raw, region + 48, "8B7CA206-4790-4B9A-B8FE-575F050F886E")
            out.putLong(region + 64, 3L * mb).putInt(region + 72, mb).putInt(region + 76, 1)
            checksumVhdx(raw, region, 65_536)
        }
        val meta = 3 * mb
        putText(raw, meta, "metadata")
        out.putShort(meta + 10, 4)
        val metadata = listOf(
            "CAA16737-FA36-4D43-B3B6-33F0AA44E76B" to 8,
            "2FA54224-CD1B-4876-B211-5DBED83BF4B8" to 8,
            "8141BF1D-A96F-4709-BA47-F233A8FAAB5F" to 4,
            "CDA348C7-445D-4471-9CC9-E9885251C556" to 4,
        )
        var data = 65_536
        metadata.forEachIndexed { index, (value, size) ->
            val item = meta + 32 + 32 * index
            guid(raw, item, value)
            out.putInt(item + 16, data).putInt(item + 20, size).putInt(item + 24, 4)
            when (index) {
                0 -> out.putInt(meta + data, mb).putInt(meta + data + 4, if (fixed) 1 else 0)
                1 -> out.putLong(meta + data, 2L * mb)
                else -> out.putInt(meta + data, 512)
            }
            data += size
        }
        out.putLong(2 * mb, 4L * mb + 6)
        raw[5 * mb - 1] = 17
        if (fixed) {
            out.putLong(2 * mb + 8, 5L * mb + 6)
            raw[5 * mb] = 18
        }
        return raw
    }
}
