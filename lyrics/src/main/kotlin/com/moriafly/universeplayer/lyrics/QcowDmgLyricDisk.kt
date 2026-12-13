package com.moriafly.universeplayer.lyrics

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private const val IMAGE_MAX_READ = 8 * 1024 * 1024
private const val IMAGE_MAX_VIRTUAL = 1L shl 40
private const val QCOW_OFFSET_MASK = 0x00ff_ffff_ffff_fe00L
private const val QCOW_COMPRESSED = 1L shl 62
private const val DMG_KOLY = 0x6b6f6c79L
private const val DMG_MISH = 0x6d697368L
private const val DMG_ZLIB = 0x80000005L
private const val DMG_MISH_HEADER = 204
private const val DMG_MISH_RUN = 40
private const val DMG_MAX_RUNS = 100_000

/** Returns an independent disk's bounded random-access guest view; never mounts it or resolves an external path. */
internal fun openQcowDmgLyricDisk(input: LyricDisk, extension: String): LyricDisk? = when (extension.lowercase()) {
    "qcow2" -> openQcowDisk(input)
    "dmg" -> openDmgDisk(input)
    else -> null
}

private fun ByteArray.imageUInt(at: Int): Long =
    (0..3).fold(0L) { result, i -> (result shl 8) or (this[at + i].toLong() and 255) }

private fun ByteArray.imageLong(at: Int): Long =
    (imageUInt(at) shl 32) or imageUInt(at + 4)

private fun validImageRange(size: Long, offset: Long, count: Long): Boolean =
    offset in 0..size && count in 0..(size - offset)

private fun LyricDisk.imageRead(offset: Long, count: Int): ByteArray? {
    if (count !in 0..IMAGE_MAX_READ || !validImageRange(size, offset, count.toLong())) return null
    return read(offset, count)?.takeIf { it.size == count }
}

private fun inflateImageChunk(data: ByteArray, size: Int, raw: Boolean, fullStream: Boolean): ByteArray? {
    val inflater = Inflater(raw)
    return try {
        val decoded = ByteArray(size)
        inflater.setInput(data)
        var count = 0
        while (count < size) {
            val n = inflater.inflate(decoded, count, size - count)
            if (n < 1) return null
            count += n
        }
        if (fullStream) {
            if (inflater.inflate(ByteArray(1)) != 0 || !inflater.finished()) return null
        }
        decoded
    } catch (_: DataFormatException) {
        null
    } finally {
        inflater.end()
    }
}

// https://www.qemu.org/docs/master/interop/qcow2.html
private fun openQcowDisk(input: LyricDisk): LyricDisk? {
    val header = input.imageRead(0, 72) ?: return null
    if (header.imageUInt(0) != 0x514649fbL) return null
    val version = header.imageUInt(4).toInt()
    if (version !in 2..3 || header.imageLong(8) != 0L ||
        header.imageUInt(16) != 0L || header.imageUInt(32) != 0L
    ) return null
    val bits = header.imageUInt(20).takeIf { it in 9..21 }?.toInt() ?: return null
    val cluster = 1 shl bits
    val size = header.imageLong(24).takeIf { it in 1..IMAGE_MAX_VIRTUAL } ?: return null
    if (version == 3) {
        val extra = input.imageRead(72, 32) ?: return null
        val hSize = extra.imageUInt(28)
        // Reject dirty/corrupt, external data, alternate compression, extended L2 or any unknown incompat feature.
        if (extra.imageLong(0) != 0L || hSize !in 104L..cluster.toLong() || hSize % 8 != 0L) return null
    }
    val l1Count = header.imageUInt(36)
    val l1 = header.imageLong(40)
    val addressSpan = (cluster / 8).toLong() * cluster
    val minL1 = (size - 1) / addressSpan + 1
    if (l1Count < minL1 || l1 < cluster || l1 % cluster != 0L ||
        !validImageRange(input.size, l1, l1Count * 8)
    ) return null
    return QcowLyricDisk(input, size, version, bits, l1, minL1)
}

private class QcowLyricDisk(
    private val source: LyricDisk, override val size: Long, private val version: Int,
    private val clusterBits: Int, private val l1: Long, private val l1Count: Long,
) : LyricDisk {
    private val cluster = 1 shl clusterBits
    private val l2Entries = cluster / 8
    private var tableAddress = -1L
    private var table = ByteArray(0)
    private var packedDescriptor = -1L
    private var packed = ByteArray(0)

    @Synchronized
    override fun read(offset: Long, count: Int): ByteArray? {
        if (count !in 0..IMAGE_MAX_READ || !validImageRange(size, offset, count.toLong())) return null
        val result = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val guest = offset + filled
            val guestCluster = guest ushr clusterBits
            val within = (guest and (cluster - 1).toLong()).toInt()
            val bytes = minOf(count - filled, cluster - within)
            val l1Index = guestCluster / l2Entries
            if (l1Index >= l1Count) return null
            val l1Entry = source.imageRead(l1 + l1Index * 8, 8)?.imageLong(0) ?: return null
            if (l1Entry and (Long.MIN_VALUE or QCOW_OFFSET_MASK).inv() != 0L) return null
            val l2 = l1Entry and QCOW_OFFSET_MASK
            if (l2 != 0L) {
                if (l2 < cluster || l2 % cluster != 0L) return null
                if (l2 != tableAddress) {
                    table = source.imageRead(l2, cluster) ?: return null
                    tableAddress = l2
                }
                val descriptor = table.imageLong((guestCluster % l2Entries).toInt() * 8)
                if (descriptor and QCOW_COMPRESSED != 0L) {
                    if (descriptor != packedDescriptor) {
                        packed = compressedCluster(descriptor) ?: return null
                        packedDescriptor = descriptor
                    }
                    packed.copyInto(result, filled, within, within + bytes)
                } else {
                    val flags = Long.MIN_VALUE or QCOW_OFFSET_MASK or (if (version == 3) 1L else 0L)
                    if (descriptor and flags.inv() != 0L) return null
                    val host = descriptor and QCOW_OFFSET_MASK
                    if (host != 0L && descriptor and 1 == 0L) {
                        if (host < cluster || host % cluster != 0L) return null
                        val data = source.imageRead(host + within, bytes) ?: return null
                        data.copyInto(result, filled)
                    }
                }
            }
            filled += bytes
        }
        return result
    }

    private fun compressedCluster(descriptor: Long): ByteArray? {
        if (descriptor < 0L) return null // Copied flag is reserved in a compressed descriptor.
        val shift = 62 - (clusterBits - 8)
        val mask = (1L shl shift) - 1
        val host = descriptor and mask
        if (host < cluster || host ushr 56 != 0L) return null
        val sectors = ((descriptor and (QCOW_COMPRESSED - 1)) ushr shift).toInt() + 1
        val packedBytes = sectors * 512 - (host % 512).toInt()
        // QCOW2's final compressed sector may also contain other data or end at EOF.
        if (host >= source.size) return null
        val raw = source.imageRead(host, minOf(packedBytes.toLong(), source.size - host).toInt()) ?: return null
        return inflateImageChunk(raw, cluster, raw = true, fullStream = false)
    }
}

private data class DmgLyricRun(
    val from: Long, val until: Long, val type: Long, val file: Long, val stored: Long,
)

// Apple UDIF reader field references: https://github.com/qemu/qemu/blob/master/block/dmg.c
private fun openDmgDisk(input: LyricDisk): LyricDisk? {
    val trailerAt = input.size - 512
    val trailer = input.imageRead(trailerAt, 512) ?: return null
    if (trailer.imageUInt(0) != DMG_KOLY || trailer.imageUInt(4) != 4L ||
        trailer.imageUInt(8) != 512L
    ) return null
    // Current trailers explicitly write 1 of 1; older single-file samples (e.g. QEMU's
    // public simple-dmg) leave both fields zero. Never open another segment.
    val segment = trailer.imageUInt(56)
    val segmentCount = trailer.imageUInt(60)
    if (!(segment == 1L && segmentCount == 1L) && !(segment == 0L && segmentCount == 0L)) return null
    val data = trailer.imageLong(24)
    val length = trailer.imageLong(32)
    val xml = trailer.imageLong(216)
    val xmlLength = trailer.imageLong(224)
    val sectors = trailer.imageLong(492).takeIf { it in 1..IMAGE_MAX_VIRTUAL / 512 } ?: return null
    if (xmlLength !in 1..IMAGE_MAX_READ.toLong() || !validImageRange(trailerAt, xml, xmlLength) ||
        !validImageRange(trailerAt, data, length) || data + length > xml
    ) return null
    val document = input.imageRead(xml, xmlLength.toInt()) ?: return null
    val maps = readDmgPlist(document, sectors, data, length) ?: return null
    return DmgLyricDisk(input, sectors * 512, maps)
}

// Apple's XML property list normally references an external Apple DTD. Use token parsing
// with DTD processing explicitly disabled, allowing the inert declaration but no internal subset.
private fun readDmgPlist(
    document: ByteArray, sectors: Long, data: Long, length: Long,
): List<DmgLyricRun>? {
    return try {
        val parser = Xml.newPullParser()
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        }
        parser.setInput(ByteArrayInputStream(document), null)
        val runs = mutableListOf<DmgLyricRun>()
        var depthOfBlkx = -1
        var keyDepth = -1
        var valueDepth = -1
        val text = StringBuilder()
        var priorKey: String? = null
        var priorDepth = -1
        var events = 0
        var entries = 0
        while (true) {
            val event = parser.nextToken()
            if (event == XmlPullParser.END_DOCUMENT) break
            val depth = parser.depth
            if (++events > 150_000 || depth > 40) return null
            when (event) {
                XmlPullParser.DOCDECL -> if ('[' in parser.text.orEmpty()) return null
                XmlPullParser.ENTITY_REF -> {
                    val entity = parser.name.orEmpty()
                    if (entity !in setOf("amp", "apos", "quot", "gt", "lt") && !entity.startsWith('#')) return null
                    // Entity references can occur in display names; no need to decode them.
                    if (keyDepth > 0 || valueDepth > 0) return null
                }
                XmlPullParser.START_TAG -> {
                    if (depth == 1 && parser.name != "plist") return null
                    when {
                        parser.name == "key" -> {
                            keyDepth = depth
                            text.clear()
                        }
                        parser.name == "array" && priorKey == "blkx" && priorDepth == depth -> depthOfBlkx = depth
                        parser.name == "data" && depthOfBlkx > 0 && depth == depthOfBlkx + 2 &&
                            priorDepth == depth && priorKey == "Data" -> {
                            valueDepth = depth
                            text.clear()
                        }
                    }
                    priorKey = null
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    val chunk = parser.text.orEmpty()
                    if (keyDepth > 0 || valueDepth > 0) {
                        if (chunk.length > (if (keyDepth > 0) 1024 else 6_000_000) - text.length) return null
                        text.append(chunk)
                    }
                }
                XmlPullParser.END_TAG -> when (depth) {
                    keyDepth -> {
                        priorKey = text.toString()
                        priorDepth = depth
                        keyDepth = -1
                    }
                    valueDepth -> {
                        if (++entries > 4096) return null
                        val encoded = text.filterNot { it in " \t\r\n" }.toString()
                        val bytes = Base64.getDecoder().decode(encoded)
                        if (!addDmgLyricRuns(runs, bytes, sectors, data, length)) return null
                        valueDepth = -1
                    }
                    depthOfBlkx -> depthOfBlkx = -1
                }
            }
        }
        runs.sortBy(DmgLyricRun::from)
        if (runs.isEmpty()) return null
        for (i in 1 until runs.size) if (runs[i - 1].until > runs[i].from) return null
        runs
    } catch (_: XmlPullParserException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun addDmgLyricRuns(
    result: MutableList<DmgLyricRun>, bytes: ByteArray, sectors: Long,
    data: Long, dataLength: Long,
): Boolean {
    if (bytes.size < DMG_MISH_HEADER || bytes.imageUInt(0) != DMG_MISH || bytes.imageUInt(4) != 1L) return false
    val first = bytes.imageLong(8)
    val partitionCount = bytes.imageLong(16)
    val relativeBase = bytes.imageLong(24)
    if (!validImageRange(sectors, first, partitionCount) || !validImageRange(dataLength, relativeBase, 0)) return false
    val count = bytes.imageUInt(200)
    if (count !in 1..(bytes.size - DMG_MISH_HEADER).toLong() / DMG_MISH_RUN || count > DMG_MAX_RUNS - result.size) return false
    for (i in 0 until count.toInt()) {
        val at = DMG_MISH_HEADER + i * DMG_MISH_RUN
        val type = bytes.imageUInt(at)
        if (type == 0x7ffffffeL || type == 0xffff_ffffL) continue // comments/terminator
        val rel = bytes.imageLong(at + 8)
        val span = bytes.imageLong(at + 16)
        if (span == 0L) continue
        if (!validImageRange(partitionCount, rel, span)) return false
        val from = (first + rel) * 512
        val plain = span * 512
        val storedInput = bytes.imageLong(at + 24)
        val storedLength = bytes.imageLong(at + 32)
        val host = when (type) {
            0L, 2L -> 0L // ZERO, IGNORE (hole)
            1L, DMG_ZLIB -> {
                if (!validImageRange(dataLength - relativeBase, storedInput, storedLength)) return false
                if (type == 1L && storedLength != plain) return false
                if (type == DMG_ZLIB && (storedLength !in 1..IMAGE_MAX_READ.toLong() || plain > IMAGE_MAX_READ)) return false
                data + relativeBase + storedInput
            }
            else -> return false // Unsupported compression is not silently presented as zero or data.
        }
        result += DmgLyricRun(from, from + plain, type, host, storedLength)
    }
    return true
}

private class DmgLyricDisk(
    private val source: LyricDisk, override val size: Long, private val runs: List<DmgLyricRun>,
) : LyricDisk {
    private var cachedAt = -1L
    private var cache = ByteArray(0)

    @Synchronized
    override fun read(offset: Long, count: Int): ByteArray? {
        if (count !in 0..IMAGE_MAX_READ || !validImageRange(size, offset, count.toLong())) return null
        val result = ByteArray(count)
        var filled = 0
        var index = runs.binarySearchBy(offset, selector = DmgLyricRun::from)
        if (index < 0) index = -index - 2
        while (filled < count) {
            val pos = offset + filled
            val chunk = runs.getOrNull(index) ?: return null
            if (pos !in chunk.from until chunk.until) return null
            val bytes = minOf((count - filled).toLong(), chunk.until - pos).toInt()
            when (chunk.type) {
                1L -> {
                    val raw = source.imageRead(chunk.file + (pos - chunk.from), bytes) ?: return null
                    raw.copyInto(result, filled)
                }
                DMG_ZLIB -> {
                    if (chunk.from != cachedAt) {
                        val raw = source.imageRead(chunk.file, chunk.stored.toInt()) ?: return null
                        cache = inflateImageChunk(raw, (chunk.until - chunk.from).toInt(), raw = false, fullStream = true) ?: return null
                        cachedAt = chunk.from
                    }
                    val within = (pos - chunk.from).toInt()
                    cache.copyInto(result, filled, within, within + bytes)
                }
            }
            filled += bytes
            index++
        }
        return result
    }
}
