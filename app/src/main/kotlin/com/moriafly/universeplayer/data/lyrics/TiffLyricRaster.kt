package com.moriafly.universeplayer.data.lyrics

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.Inflater
import kotlin.math.sqrt

internal sealed interface TiffLyricFrame {
    class Argb(val width: Int, val height: Int, val pixels: IntArray) : TiffLyricFrame
    class Jpeg(val bytes: ByteArray, val orientation: Int) : TiffLyricFrame
}

private const val TIFF_PAGE_LIMIT = 12
private const val TIFF_IFD_LIMIT = 48
private const val TIFF_META_BYTES = 2 * 1024 * 1024
private const val TIFF_STRIP_LIMIT = 16 * 1024 * 1024
private const val TIFF_WORK_BYTES = 80L * 1024 * 1024
private const val TIFF_JPEG_LIMIT = 24 * 1024 * 1024
private const val TIFF_STRIP_COUNT = 4096
private const val TIFF_JPEG_COMPRESSION = 7

internal const val RASTER_OUTPUT_PIXELS = 4_000_000
internal const val RASTER_OUTPUT_SIDE = 2560
private const val RASTER_SOURCE_SIDE = 16_384
private const val RASTER_SOURCE_PIXELS = 48_000_000L

internal fun rasterOutputSize(width: Int, height: Int): Pair<Int, Int>? {
    if (width !in 1..RASTER_SOURCE_SIDE || height !in 1..RASTER_SOURCE_SIDE ||
        width.toLong() * height > RASTER_SOURCE_PIXELS
    ) return null
    val scale = minOf(
        1.0,
        RASTER_OUTPUT_SIDE.toDouble() / maxOf(width, height),
        sqrt(RASTER_OUTPUT_PIXELS.toDouble() / width / height),
    )
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

/** Bounded classic TIFF strips and local DNG preview IFDs; no raw CFA or external references. */
internal fun visitTiffLyricFrames(
    file: File,
    dngPreview: Boolean,
    checkActive: () -> Unit,
    consume: (TiffLyricFrame) -> Boolean,
) {
    RandomAccessFile(file, "r").use { input ->
        val raster = TiffLyricReader.open(input, checkActive) ?: return
        val pages = raster.pages(dngPreview)
        for (page in pages) {
            checkActive()
            val image = raster.frame(page) ?: continue
            if (!consume(image)) return
        }
    }
}

private data class TiffTag(val type: Int, val count: Long, val area: ByteArray)
private data class TiffDirectory(val tags: Map<Int, TiffTag>, val subdirectory: Boolean)

private class TiffLyricReader(
    private val input: RandomAccessFile,
    private val le: Boolean,
    private val first: Long,
    private val checkActive: () -> Unit,
) {
    private val size = input.length()
    private var metadata = 0
    private var work = 0L

    fun pages(dng: Boolean): List<TiffDirectory> {
        val pending = ArrayDeque<Pair<Long, Boolean>>()
        val seen = mutableSetOf<Long>()
        val dirs = mutableListOf<TiffDirectory>()
        pending.add(first to false)
        while (pending.isNotEmpty() && seen.size < TIFF_IFD_LIMIT) {
            checkActive()
            val (offset, nested) = pending.removeFirst()
            if (offset < 8 || !seen.add(offset)) continue
            val header = meta(offset, 2) ?: continue
            val count = u16(header, 0)
            if (count !in 1..1024) continue
            val data = meta(offset + 2, count * 12 + 4) ?: continue
            val tags = mutableMapOf<Int, TiffTag>()
            repeat(count) { index ->
                val p = index * 12
                val key = u16(data, p)
                if (key in wantedTags) {
                    tags[key] = TiffTag(u16(data, p + 2), u32(data, p + 4), data.copyOfRange(p + 8, p + 12))
                }
            }
            dirs.add(TiffDirectory(tags, nested))
            val next = u32(data, count * 12)
            if (next != 0L) pending.add(next to nested)
            val subs = if (dng) values(tags[330], 24) else null
            subs?.forEach { if (it != 0L) pending.add(it to true) }
        }
        if (dng) {
            // Do not OCR a camera's CFA mosaic. Try the largest usable embedded preview first.
            return dirs.filter {
                scalar(it.tags, 262) !in setOf(32_803L, 34_892L) ||
                    scalar(it.tags, 513) >= 8L && scalar(it.tags, 514) > 0L
            }
                .sortedByDescending { score(it.tags) }.take(TIFF_PAGE_LIMIT)
        }
        return dirs.filter { !it.subdirectory && scalar(it.tags, 254, 0) and 1L == 0L }.take(TIFF_PAGE_LIMIT)
    }

    private fun score(tags: Map<Int, TiffTag>): Long =
        scalar(tags, 256).coerceIn(1, 100_000) * scalar(tags, 257).coerceIn(1, 100_000)

    fun frame(directory: TiffDirectory): TiffLyricFrame? {
        val tags = directory.tags
        val orientation = scalar(tags, 274, 1).toInt().takeIf { it in 1..8 } ?: 1
        val jpegStart = scalar(tags, 513)
        val jpegBytes = scalar(tags, 514)
        if (jpegStart >= 8 && jpegBytes in 4L..TIFF_JPEG_LIMIT.toLong()) {
            rawJpeg(jpegStart, jpegBytes.toInt(), orientation)?.let { return it }
        }
        val compression = scalar(tags, 259, 1).toInt()
        if (compression == TIFF_JPEG_COMPRESSION || compression == 6) {
            // Some preview IFDs contain one self-contained JPEG stream rather than RGB strips.
            val offsets = values(tags[273] ?: tags[324], 2)
            val counts = values(tags[279] ?: tags[325], 2)
            if (offsets?.size == 1 && counts?.size == 1 && counts[0] in 4L..TIFF_JPEG_LIMIT.toLong()) {
                return rawJpeg(offsets[0], counts[0].toInt(), orientation)
            }
            return null
        }
        if (compression !in setOf(1, 5, 8, 32946, 32773)) return null
        if (scalar(tags, 284, 1) != 1L) return null // chunky planar configuration only
        val width = scalar(tags, 256).toInt()
        val height = scalar(tags, 257).toInt()
        val (outW, outH) = rasterOutputSize(width, height) ?: return null
        val photometric = scalar(tags, 262).toInt()
        val samples = scalar(tags, 277, 1).toInt()
        val bits = values(tags[258], 6)?.let { values ->
            val first = values.firstOrNull()?.toInt() ?: return null
            if (values.any { it != first.toLong() } || values.size != 1 && values.size != samples) return null
            first
        } ?: 1
        when (photometric) {
            0, 1 -> if (samples !in 1..2 || bits !in setOf(1, 2, 4, 8, 16)) return null
            2 -> if (samples !in 3..4 || bits !in setOf(8, 16)) return null
            3 -> if (samples != 1 || bits !in setOf(1, 2, 4, 8)) return null
            else -> return null
        }
        if (samples > 1 && bits < 8) return null
        val sampleForm = values(tags[339], 6)
        if (sampleForm != null && sampleForm.any { it != 1L }) return null
        val fillOrder = scalar(tags, 266, 1)
        if (fillOrder !in 1L..2L || fillOrder == 2L && (bits >= 8 || compression == 5)) return null
        val predictor = scalar(tags, 317, 1)
        if (predictor !in 1L..2L || predictor == 2L && bits < 8) return null
        val map = if (photometric == 3) {
            val colors = 1 shl bits
            values(tags[320], colors * 3)?.takeIf { it.size == colors * 3 } ?: return null
        } else null
        val alphaType = values(tags[338], 6)?.firstOrNull()?.toInt()
        val hasAlpha = (alphaType == 1 || alphaType == 2) && (photometric == 2 && samples == 4 || photometric in 0..1 && samples == 2)
        val associatedAlpha = alphaType == 1
        val rows = scalar(tags, 278, height.toLong()).coerceAtMost(height.toLong()).toInt()
        if (rows <= 0) return null
        val strips = ((height.toLong() + rows - 1) / rows).toInt()
        if (strips !in 1..TIFF_STRIP_COUNT) return null
        val offsets = values(tags[273], TIFF_STRIP_COUNT)?.takeIf { it.size == strips } ?: return null
        val sizes = values(tags[279], TIFF_STRIP_COUNT)?.takeIf { it.size == strips } ?: return null
        val rowBytes = (width.toLong() * samples * bits + 7) / 8
        if (rowBytes !in 1L..TIFF_STRIP_LIMIT.toLong()) return null
        val rotate = orientation >= 5
        val imageW = if (rotate) outH else outW
        val imageH = if (rotate) outW else outH
        val result = IntArray(outW * outH)
        val srcX = IntArray(outW) { it.toLong().times(width).div(outW).toInt() }
        var nextY = 0
        for (strip in 0 until strips) {
            checkActive()
            val packed = sizes[strip]
            val from = offsets[strip]
            val baseY = strip * rows
            val nRows = minOf(rows, height - baseY)
            val rawBytes = rowBytes * nRows
            if (from < 8 || packed <= 0 || from > size || packed > size - from) return null
            val unpacked = if (compression != 1) {
                if (packed > TIFF_STRIP_LIMIT || rawBytes > TIFF_STRIP_LIMIT || !spend(packed + rawBytes)) return null
                val encoded = read(from, packed.toInt()) ?: return null
                when (compression) {
                    5 -> unpackTiffLzw(encoded, rawBytes.toInt())
                    32773 -> unpackTiffPackBits(encoded, rawBytes.toInt())
                    else -> inflateTiff(encoded, rawBytes.toInt())
                } ?: return null
            } else {
                if (packed < rawBytes) return null
                null
            }
            while (nextY < outH) {
                val srcY = nextY.toLong().times(height).div(outH).toInt()
                if (srcY >= baseY + nRows) break
                if (nextY % 16 == 0) checkActive()
                val relativeY = srcY - baseY
                if (relativeY < 0) return null
                val data: ByteArray
                val start: Int
                if (unpacked == null) {
                    if (!spend(rowBytes)) return null
                    data = read(from + relativeY * rowBytes, rowBytes.toInt()) ?: return null
                    start = 0
                } else {
                    data = unpacked
                    start = (relativeY * rowBytes).toInt()
                }
                if (predictor == 2L) undifference(data, start, width * samples, samples, bits)
                for (x in 0 until outW) {
                    val color = pixel(data, start, srcX[x], photometric, samples, bits, fillOrder == 2L, map,
                        hasAlpha, associatedAlpha)
                    val dest = when (orientation) {
                        2 -> nextY * imageW + (outW - 1 - x)
                        3 -> (outH - 1 - nextY) * imageW + (outW - 1 - x)
                        4 -> (outH - 1 - nextY) * imageW + x
                        5 -> x * imageW + nextY
                        6 -> x * imageW + (outH - 1 - nextY)
                        7 -> (outW - 1 - x) * imageW + (outH - 1 - nextY)
                        8 -> (outW - 1 - x) * imageW + nextY
                        else -> nextY * imageW + x
                    }
                    result[dest] = color
                }
                nextY++
            }
        }
        return if (nextY == outH) TiffLyricFrame.Argb(imageW, imageH, result) else null
    }

    private fun pixel(
        data: ByteArray, from: Int, x: Int, photometric: Int, samples: Int, depth: Int, reverse: Boolean,
        map: LongArray?, alpha: Boolean, associated: Boolean,
    ): Int {
        val max = (1 shl depth) - 1
        fun sample(channel: Int): Int {
            val index = x * samples + channel
            return when (depth) {
                8 -> data[from + index].toInt() and 255
                16 -> u16(data, from + 2 * index)
                else -> {
                    val bit = index * depth
                    val value = data[from + bit / 8].toInt() and 255
                    val ordered = if (reverse) Integer.reverse(value) ushr 24 else value
                    (ordered ushr (8 - depth - bit % 8)) and max
                }
            }
        }
        fun gray(channel: Int) = sample(channel) * 255 / max
        val a = if (alpha) gray(samples - 1) else 255
        // OCR sees the image as printed on white, including transparency in image editors.
        fun onWhite(c: Int): Int =
            if (associated) (c + 255 - a).coerceAtMost(255) else (c * a + 255 * (255 - a) + 127) / 255
        val first = gray(0)
        val r: Int
        val g: Int
        val b: Int
        if (map != null) {
            val band = 1 shl depth
            val index = sample(0)
            r = (map[index].toInt() ushr 8) and 255
            g = (map[index + band].toInt() ushr 8) and 255
            b = (map[index + band * 2].toInt() ushr 8) and 255
        } else if (photometric == 2) {
            r = first; g = gray(1); b = gray(2)
        } else {
            r = if (photometric == 0) 255 - first else first
            g = r; b = r
        }
        return 0xff000000.toInt() or (onWhite(r) shl 16) or (onWhite(g) shl 8) or onWhite(b)
    }

    private fun undifference(data: ByteArray, start: Int, total: Int, stride: Int, bits: Int) {
        if (bits == 8) {
            for (i in stride until total) data[start + i] = (data[start + i] + data[start + i - stride]).toByte()
        } else {
            for (i in stride until total) {
                val offset = start + 2 * i
                val sum = u16(data, offset) + u16(data, offset - 2 * stride)
                data[offset + if (le) 0 else 1] = sum.toByte()
                data[offset + if (le) 1 else 0] = (sum ushr 8).toByte()
            }
        }
    }

    private fun rawJpeg(start: Long, n: Int, orientation: Int): TiffLyricFrame.Jpeg? {
        val header = read(start, 3) ?: return null
        if (header[0] != 0xff.toByte() || header[1] != 0xd8.toByte() || header[2] != 0xff.toByte() ||
            !spend(n.toLong())
        ) return null
        val bytes = read(start, n) ?: return null
        return TiffLyricFrame.Jpeg(bytes, orientation)
    }

    private fun spend(bytes: Long): Boolean {
        if (bytes < 0 || bytes > TIFF_WORK_BYTES - work) return false
        work += bytes
        return true
    }

    private fun scalar(tags: Map<Int, TiffTag>, id: Int, default: Long = -1): Long =
        values(tags[id], 1)?.singleOrNull() ?: default

    private fun values(tag: TiffTag?, cap: Int): LongArray? {
        if (tag == null || tag.count !in 1..cap.toLong()) return null
        val item = when (tag.type) { 1 -> 1; 3 -> 2; 4, 13 -> 4; else -> return null }
        val count = tag.count.toInt()
        val bytes = if (item * count <= 4) tag.area else meta(u32(tag.area, 0), item * count) ?: return null
        return LongArray(count) { index ->
            when (item) {
                1 -> (bytes[index].toInt() and 255).toLong()
                2 -> u16(bytes, index * 2).toLong()
                else -> u32(bytes, index * 4)
            }
        }
    }

    private fun meta(offset: Long, count: Int): ByteArray? {
        if (count > TIFF_META_BYTES - metadata) return null
        metadata += count
        return read(offset, count)
    }

    private fun read(offset: Long, count: Int): ByteArray? {
        if (offset < 0 || offset > size || count < 0 || count.toLong() > size - offset) return null
        return try {
            input.seek(offset)
            ByteArray(count).also { input.readFully(it) }
        } catch (_: IOException) {
            null
        }
    }

    private fun u16(a: ByteArray, p: Int): Int {
        val x = a[p].toInt() and 255
        val y = a[p + 1].toInt() and 255
        return if (le) x or (y shl 8) else (x shl 8) or y
    }

    private fun u32(a: ByteArray, p: Int): Long {
        val x = u16(a, p).toLong()
        val y = u16(a, p + 2).toLong()
        return if (le) x or (y shl 16) else (x shl 16) or y
    }

    companion object {
        private val wantedTags = setOf(254, 256, 257, 258, 259, 262, 266, 273, 274, 277, 278, 279, 284, 317,
            320, 324, 325, 330, 338, 339, 513, 514)

        fun open(input: RandomAccessFile, checkActive: () -> Unit): TiffLyricReader? {
            if (input.length() < 8) return null
            val h = ByteArray(8).also { input.readFully(it) }
            val le = when {
                h[0] == 'I'.code.toByte() && h[1] == 'I'.code.toByte() -> true
                h[0] == 'M'.code.toByte() && h[1] == 'M'.code.toByte() -> false
                else -> return null
            }
            val reader = TiffLyricReader(input, le, 0, checkActive)
            if (reader.u16(h, 2) != 42) return null
            return TiffLyricReader(input, le, reader.u32(h, 4), checkActive)
        }
    }
}

private fun unpackTiffPackBits(source: ByteArray, expected: Int): ByteArray? {
    val out = ByteArray(expected)
    var from = 0
    var to = 0
    while (from < source.size && to < expected) {
        val token = source[from++].toInt()
        if (token >= 0) {
            val count = token + 1
            if (count > source.size - from || count > expected - to) return null
            source.copyInto(out, to, from, from + count)
            from += count; to += count
        } else if (token != -128) {
            val count = 1 - token
            if (from >= source.size || count > expected - to) return null
            out.fill(source[from++], to, to + count)
            to += count
        }
    }
    return out.takeIf { to == expected }
}

private fun inflateTiff(source: ByteArray, expected: Int): ByteArray? {
    val inflater = Inflater()
    try {
        val out = ByteArray(expected)
        inflater.setInput(source)
        var n = 0
        while (n < expected) {
            val count = inflater.inflate(out, n, expected - n)
            if (count <= 0) return null
            n += count
        }
        val extra = inflater.inflate(ByteArray(1))
        return out.takeIf { extra == 0 && inflater.finished() }
    } catch (_: java.util.zip.DataFormatException) {
        return null
    } finally {
        inflater.end()
    }
}

/** TIFF 6.0 MSB-first LZW with early-change bit widths and bounded dictionary. */
private fun unpackTiffLzw(source: ByteArray, expected: Int): ByteArray? {
    val out = ByteArray(expected)
    val prefix = IntArray(4096)
    val suffix = ByteArray(4096)
    val reverse = ByteArray(4096)
    var read = 0
    var bits = 0
    var accumulator = 0
    var width = 9
    var next = 258
    var previous = -1
    var first = 0
    var written = 0
    while (written < expected) {
        while (bits < width) {
            if (read == source.size) return null
            accumulator = (accumulator shl 8) or (source[read++].toInt() and 255)
            bits += 8
        }
        bits -= width
        val code = (accumulator ushr bits) and ((1 shl width) - 1)
        if (code == 256) {
            width = 9; next = 258; previous = -1
            continue
        }
        if (code == 257) return null
        if (code > next || code == next && previous < 0) return null
        var node = code
        var count = 0
        if (code == next) {
            reverse[count++] = first.toByte()
            node = previous
        }
        while (node >= 258) {
            if (node >= next || count == reverse.size) return null
            reverse[count++] = suffix[node]
            node = prefix[node]
        }
        if (node !in 0..255 || count == reverse.size) return null
        first = node
        reverse[count++] = first.toByte()
        if (count > expected - written) return null
        for (i in count - 1 downTo 0) out[written++] = reverse[i]
        if (previous >= 0 && next < 4096) {
            prefix[next] = previous
            suffix[next] = first.toByte()
            next++
            if (width < 12 && next == (1 shl width) - 1) width++
        }
        previous = code
    }
    return out
}
