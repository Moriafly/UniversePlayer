package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VmdkVdiLyricDiskTest {
    @Test fun vdiPreservesSparseMapAndBlockExtra() {
        val vdi = openVmdkVdiLyricDisk(testDisk(vdiImage()), ".vdi")!!
        assertEquals(1536L, vdi.size)
        assertArrayEquals(byteArrayOf(10, 11, 0, 0), vdi.read(510, 4))
        assertArrayEquals(byteArrayOf(0, 0, 21, 22), vdi.read(1022, 4))
        assertNull(vdi.read(1535, 2))
    }

    @Test fun vdiRejectsParentsAndMalformedBlockPointers() {
        assertNull(openVmdkVdiLyricDisk(testDisk(vdiImage().also { it[424] = 1 }), "vdi"))
        val bad = vdiImage().also { it[512] = 9 }
        assertNull(openVmdkVdiLyricDisk(testDisk(bad), "vdi")!!.read(0, 1))
    }

    @Test fun vmdkReadsGrainsAndHoles() {
        val vmdk = openVmdkVdiLyricDisk(testDisk(vmdkImage()), ".vmdk")!!
        assertEquals(1536L, vmdk.size)
        assertArrayEquals(byteArrayOf(10, 11, 0, 0), vmdk.read(510, 4))
        assertArrayEquals(byteArrayOf(0, 0, 21, 22), vmdk.read(1022, 4))
        assertNull(vmdk.read(1535, 2))
    }

    @Test fun vmdkRejectsExternalOrDifferencingDisk() {
        assertNull(openVmdkVdiLyricDisk(testDisk("# Disk DescriptorFile\nRW 3 FLAT \"outer.raw\" 0".encodeToByteArray()), "vmdk"))
        val bad = vmdkImage("12345678")
        assertNull(openVmdkVdiLyricDisk(testDisk(bad), "vmdk"))
        val invalidDirectory = vmdkImage().also { it[1024] = 80 }
        assertNull(openVmdkVdiLyricDisk(testDisk(invalidDirectory), "vmdk")!!.read(0, 1))
    }

    private fun testDisk(bytes: ByteArray): LyricDisk = object : LyricDisk {
        override val size = bytes.size.toLong()
        override fun read(offset: Long, count: Int): ByteArray? =
            if (offset < 0 || count < 0 || offset + count > size) null
            else bytes.copyOfRange(offset.toInt(), offset.toInt() + count)
    }

    private fun vdiImage(): ByteArray {
        val extra = 16
        val data = ByteArray(1024 + 2 * (512 + extra))
        val h = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(64, 0xbeda107f.toInt())
        h.putInt(68, 0x00010001)
        h.putInt(72, 384)
        h.putInt(76, 1)
        h.putInt(340, 512)
        h.putInt(344, 1024)
        h.putInt(360, 512)
        h.putLong(368, 1536)
        h.putInt(376, 512)
        h.putInt(380, extra)
        h.putInt(384, 3)
        h.putInt(388, 2)
        h.putInt(512, 1)
        h.putInt(516, -1)
        h.putInt(520, 0)
        val first = 1024 + (512 + extra) + extra
        val last = 1024 + extra
        data[first + 510] = 10
        data[first + 511] = 11
        data[last] = 21
        data[last + 1] = 22
        return data
    }

    private fun vmdkImage(parent: String = "ffffffff"): ByteArray {
        val data = ByteArray(6 * 512)
        val h = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(0, 0x564d444b)
        h.putInt(4, 1)
        h.putInt(8, 1)
        h.putLong(12, 3)
        h.putLong(20, 1)
        h.putLong(28, 1)
        h.putLong(36, 1)
        h.putInt(44, 4)
        h.putLong(56, 2)
        h.putLong(64, 4)
        val descriptor = "# Disk DescriptorFile\nversion=1\nparentCID=" + parent +
            "\ncreateType=\"monolithicSparse\"\nRW 3 SPARSE \"demo.vmdk\"\n"
        descriptor.encodeToByteArray().copyInto(data, 512)
        h.putInt(1024, 3)
        h.putInt(1536, 5)
        h.putInt(1540, 0)
        h.putInt(1544, 4)
        data[5 * 512 + 510] = 10
        data[5 * 512 + 511] = 11
        data[4 * 512] = 21
        data[4 * 512 + 1] = 22
        return data
    }
}
