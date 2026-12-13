package com.moriafly.universeplayer.lyrics

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val VM_SECTOR = 512L
private const val VM_READ_LIMIT = 16 * 1024 * 1024
private const val VDI_MAGIC = 0xbeda107fL
private const val VMDK_MAGIC = 0x564d444bL
private const val VDI_FREE = 0xffffffffL
private const val VDI_ZERO = 0xfffffffeL
private const val MAX_VM_DESCRIPTORS = 1024 * 1024

internal fun openVmdkVdiLyricDisk(input: LyricDisk, extension: String): LyricDisk? = try {
    when (extension.lowercase().removePrefix(".")) {
        "vmdk" -> openSparseVmdk(input)
        "vdi" -> openVdi(input)
        else -> null
    }
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

private fun LyricDisk.checkedRead(offset: Long, count: Int): ByteArray? {
    if (offset < 0 || count < 0 || offset > size || count.toLong() > size - offset) return null
    return read(offset, count)?.takeIf { it.size == count }
}

private fun ByteArray.le() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.u32(index: Int) = getInt(index).toLong() and 0xffffffffL
private fun ceilUnits(size: Long, unit: Long) = size / unit + if (size % unit == 0L) 0 else 1
private fun isPowerOfTwo(value: Long) = value > 0 && value and (value - 1) == 0L

/** Negative physical offsets distinguish unallocated data (zero) from malformed data (null). */
private class VmMappedLyricDisk(
    private val image: LyricDisk,
    override val size: Long,
    private val block: Long,
    private val locate: (Long) -> Long?,
) : LyricDisk {
    override fun read(offset: Long, count: Int): ByteArray? {
        if (offset < 0 || offset > size || count !in 0..VM_READ_LIMIT || count.toLong() > size - offset) return null
        val output = ByteArray(count)
        var dest = 0
        while (dest < count) {
            val offsetInDisk = offset + dest
            val within = offsetInDisk % block
            val chunk = minOf((count - dest).toLong(), block - within).toInt()
            val position = locate(offsetInDisk / block) ?: return null
            if (position >= 0) {
                val bytes = image.checkedRead(position + within, chunk) ?: return null
                bytes.copyInto(output, dest)
            }
            dest += chunk
        }
        return output
    }
}

// VDI 1.1 native header and BAT (QEMU block/vdi.c, VirtualBox VD backend).
private fun openVdi(input: LyricDisk): LyricDisk? {
    val data = input.checkedRead(0, 456) ?: return null
    val header = data.le()
    if (header.u32(64) != VDI_MAGIC || header.u32(68) != 0x00010001L) return null
    val headerSize = header.u32(72)
    val imageType = header.u32(76)
    val map = header.u32(340)
    val start = header.u32(344)
    val sectorSize = header.u32(360)
    val diskSize = header.getLong(368)
    val block = header.u32(376)
    val extra = header.u32(380)
    val slots = header.u32(384)
    val allocated = header.u32(388)
    if (headerSize < 384 || imageType !in 1L..2L || sectorSize != VM_SECTOR ||
        data.copyOfRange(424, 456).any { it != 0.toByte() } ||
        diskSize <= 0 || diskSize % sectorSize != 0L || !isPowerOfTwo(block) ||
        block !in VM_SECTOR..(32 * 1024 * 1024L) || extra > block ||
        slots != ceilUnits(diskSize, block) || allocated > slots ||
        (imageType == 2L && allocated != slots)) return null
    val storedBlock = block + extra
    if (map < 72 + headerSize || map % VM_SECTOR != 0L || start % VM_SECTOR != 0L ||
        start < map + slots * 4 || start > input.size ||
        allocated > (input.size - start) / storedBlock) return null
    return VmMappedLyricDisk(input, diskSize, block) { index ->
        when (val mapped = input.checkedRead(map + index * 4, 4)?.le()?.u32(0)) {
            VDI_FREE, VDI_ZERO -> if (imageType == 1L) -1L else null
            null -> null
            else -> if (mapped < allocated) start + mapped * storedBlock + extra else null
        }
    }
}

private val vmDescriptorParent = Regex("""(?im)^\s*parentFileNameHint\s*=""")
private val vmDescriptorCid = Regex("""(?im)^\s*parentCID\s*=\s*([0-9a-f]{8})\s*$""")
private val vmDescriptorType = Regex("""(?im)^\s*createType\s*=\s*"([^"]+)"\s*$""")
private val vmDescriptorExtent = Regex("""(?im)^\s*(?:RW|RDONLY|NOACCESS)\s+.*$""")
private val vmSparseExtent = Regex("""(?i)^\s*(?:RW|RDONLY)\s+(\d+)\s+SPARSE\s+"[^"]+"\s*$""")

// VMware sparse format header, with QEMU's GD/GT interpretation for monolithicSparse.
private fun openSparseVmdk(input: LyricDisk): LyricDisk? {
    val header = input.checkedRead(0, VM_SECTOR.toInt())?.le() ?: return null
    if (header.u32(0) != VMDK_MAGIC || header.u32(4) !in 1L..3L) return null
    val flags = header.u32(8)
    val sectors = header.getLong(12)
    val grain = header.getLong(20)
    val descriptorSector = header.getLong(28)
    val descriptorSectors = header.getLong(36)
    val gteCount = header.u32(44)
    val directory = header.getLong(56)
    val overhead = header.getLong(64)
    val compressed = header.getShort(77).toInt() and 65535
    if (flags and 0x30000 != 0L || compressed != 0 ||
        sectors <= 0 || sectors > Long.MAX_VALUE / VM_SECTOR ||
        !isPowerOfTwo(grain) || grain !in 1L..65536L ||
        !isPowerOfTwo(gteCount) || gteCount !in 1L..4096L ||
        descriptorSector <= 0 || descriptorSectors !in 1L..(MAX_VM_DESCRIPTORS / VM_SECTOR) ||
        descriptorSector > input.size / VM_SECTOR ||
        directory <= 0 || overhead <= directory || overhead > input.size / VM_SECTOR ||
        descriptorSector >= overhead || descriptorSectors > overhead - descriptorSector) return null
    val descriptor = input.checkedRead(descriptorSector * VM_SECTOR, (descriptorSectors * VM_SECTOR).toInt())
        ?.decodeToString()?.substringBefore('\u0000') ?: return null
    if (vmDescriptorParent.containsMatchIn(descriptor) ||
        !vmDescriptorCid.find(descriptor)?.groupValues?.get(1).equals("ffffffff", true) ||
        !vmDescriptorType.find(descriptor)?.groupValues?.get(1).equals("monolithicSparse", true)) return null
    val extents = vmDescriptorExtent.findAll(descriptor).take(2).toList()
    val extent = extents.singleOrNull()?.value?.let(vmSparseExtent::matchEntire) ?: return null
    if (extent.groupValues[1].toLongOrNull() != sectors) return null

    val grainSize = grain * VM_SECTOR
    val diskSize = sectors * VM_SECTOR
    val gtSize = gteCount * 4
    val grains = ceilUnits(sectors, grain)
    val entries = ceilUnits(grains, gteCount)
    val directoryByte = directory * VM_SECTOR
    val overheadByte = overhead * VM_SECTOR
    if (entries > (overheadByte - directoryByte) / 4) return null
    // Each entry is read on demand to avoid allocating the guest disk index in memory.
    return VmMappedLyricDisk(input, diskSize, grainSize) locate@{ index ->
        val table = input.checkedRead(directoryByte + index / gteCount * 4, 4)?.le()?.u32(0)
            ?: return@locate null
        if (table == 0L) return@locate -1L
        val tableByte = table * VM_SECTOR
        if (tableByte < VM_SECTOR || tableByte > overheadByte || gtSize > overheadByte - tableByte) return@locate null
        val entry = input.checkedRead(tableByte + (index % gteCount) * 4, 4)?.le()?.u32(0)
            ?: return@locate null
        val offset = entry * VM_SECTOR
        when {
            entry == 0L || entry == 1L && flags and 4 != 0L -> -1L
            offset < overheadByte || offset > input.size || grainSize > input.size - offset -> null
            else -> offset
        }
    }
}
