package com.moriafly.universeplayer.lyrics

/** Blu-ray presentation graphics carried in a SUP elementary stream. */
internal fun decodePgsSubtitles(bytes: ByteArray): List<BitmapSubtitleCue> =
    PgsReader(bytes).read()

private class PgsReader(private val input: ByteArray) {
    private val objects = hashMapOf<Int, PgsObject>()
    private val palettes = hashMapOf<Int, IntArray>()
    private val windows = hashMapOf<Int, PgsRect>()
    private val result = mutableListOf<BitmapSubtitleCue>()
    private var pending: PgsComposition? = null
    private var active: BitmapSubtitleCue? = null
    private var lastClock = -1L
    private var wrap = 0L
    private var lastPresentation = -1L
    private var cachedBytes = 0L
    private var allocated = 0L
    private var work = 0L
    private var retained = 0L

    fun read(): List<BitmapSubtitleCue> {
        if (input.size !in 13..MAX_INPUT) return emptyList()
        return try {
            var pos = 0
            var segments = 0
            while (pos < input.size && result.size < MAX_CUES) {
                if (++segments > MAX_SEGMENTS) throw InvalidPgs()
                val header = PgsCursor(input, pos, input.size)
                if (header.u8() != 'P'.code || header.u8() != 'G'.code) throw InvalidPgs()
                val pts = header.u32()
                header.u32() // decoding timestamp, not the display clock
                val kind = header.u8()
                val size = header.u16()
                if (size > header.remaining) throw InvalidPgs()
                val payload = PgsCursor(input, header.pos, header.pos + size)
                when (kind) {
                    0x14 -> palette(payload)
                    0x15 -> image(payload)
                    0x16 -> composition(payload, pts)
                    0x17 -> window(payload)
                    0x80 -> {
                        if (size != 0) throw InvalidPgs()
                        present()
                    }
                }
                pos = header.pos + size
            }
            if (pending != null) throw InvalidPgs()
            active?.let { if (result.size < MAX_CUES) result.add(it) }
            result
        } catch (_: InvalidPgs) {
            // Keep only earlier cues whose end was established by a complete display set.
            result
        }
    }

    private fun composition(p: PgsCursor, clock: Long) {
        if (pending != null) throw InvalidPgs()
        if (lastClock >= 0 && lastClock - clock > 0x80000000L) wrap += 0x100000000L
        lastClock = clock
        val stamp = (clock + wrap) / 90
        if (stamp < lastPresentation) throw InvalidPgs()
        val width = p.u16()
        val height = p.u16()
        if (width !in 1..4096 || height !in 1..2160) throw InvalidPgs()
        p.u8() // frame rate
        p.u16() // composition sequence number
        if ((p.u8() and 0xc0) != 0) {
            objects.clear()
            palettes.clear()
            windows.clear()
            cachedBytes = 0
        }
        p.u8() // palette update flag; subsequent PDS segments carry the update
        val paletteId = p.u8()
        val count = p.u8()
        if (count > MAX_OBJECTS) throw InvalidPgs()
        val layers = List(count) {
            val objectId = p.u16()
            val windowId = p.u8()
            val cropped = (p.u8() and 0x80) != 0
            val x = p.u16()
            val y = p.u16()
            PgsLayer(objectId, windowId, x, y, if (cropped) p.rect() else null)
        }
        if (p.remaining != 0) throw InvalidPgs()
        pending = PgsComposition(stamp, width, height, paletteId, layers)
    }

    private fun window(p: PgsCursor) {
        val count = p.u8()
        if (count > MAX_OBJECTS) throw InvalidPgs()
        windows.clear()
        repeat(count) { windows[p.u8()] = p.rect() }
        if (p.remaining != 0) throw InvalidPgs()
    }

    private fun palette(p: PgsCursor) {
        val id = p.u8()
        p.u8() // version
        if (p.remaining % 5 != 0 || p.remaining > 256 * 5) throw InvalidPgs()
        val colors = palettes.getOrPut(id) { IntArray(256) }
        val hd = (pending?.height ?: 1080) > 576
        while (p.remaining > 0) {
            val index = p.u8()
            val y = p.u8() - 16
            val cr = p.u8() - 128
            val cb = p.u8() - 128
            val a = p.u8()
            fun channel(r: Int, b: Int): Int =
                ((298 * y + r * cr + b * cb + 128) shr 8).coerceIn(0, 255)
            val red = channel(if (hd) 459 else 409, 0)
            val green = channel(if (hd) -136 else -208, if (hd) -55 else -100)
            val blue = channel(0, if (hd) 541 else 516)
            colors[index] = (a shl 24) or (red shl 16) or (green shl 8) or blue
        }
    }

    private fun image(p: PgsCursor) {
        val id = p.u16()
        val version = p.u8()
        val sequence = p.u8()
        val first = (sequence and 0x80) != 0
        val last = (sequence and 0x40) != 0
        val obj = if (first) {
            val bytes = p.u24() - 4 // the length field includes the dimensions
            val w = p.u16()
            val h = p.u16()
            checkDimensions(w, h)
            if (bytes !in 1..MAX_OBJECT_BYTES || p.remaining > bytes) throw InvalidPgs()
            val previous = objects[id]
            if (previous == null && objects.size >= MAX_OBJECTS) throw InvalidPgs()
            cachedBytes += bytes - (previous?.rle?.size ?: 0)
            allocated += bytes
            if (cachedBytes > MAX_CACHE || allocated > MAX_ALLOCATED) throw InvalidPgs()
            PgsObject(version, w, h, ByteArray(bytes)).also { objects[id] = it }
        } else {
            objects[id]?.takeIf { it.version == version && !it.complete } ?: throw InvalidPgs()
        }
        if (p.remaining > obj.rle.size - obj.used) throw InvalidPgs()
        obj.used += p.copyTo(obj.rle, obj.used)
        if (last != (obj.used == obj.rle.size)) throw InvalidPgs()
        obj.complete = last
    }

    private fun present() {
        val comp = pending ?: return
        pending = null
        val next = if (comp.layers.isNotEmpty()) render(comp) else null
        val previous = active
        if (previous != null && next != null &&
            previous.width == next.width && previous.height == next.height &&
            previous.pixels.contentEquals(next.pixels)
        ) {
            lastPresentation = comp.stamp
            return
        }

        if (previous != null) {
            if (comp.stamp > previous.startMillis) {
                retained += previous.pixels.size
                if (retained > MAX_RETAINED_PIXELS) throw InvalidPgs()
                result.add(previous.copy(endMillis = comp.stamp))
            }
        }
        active = next?.takeIf { retained + it.pixels.size <= MAX_RETAINED_PIXELS }
            ?: if (next != null) throw InvalidPgs() else null
        lastPresentation = comp.stamp
    }

    private fun render(c: PgsComposition): BitmapSubtitleCue? {
        val palette = palettes[c.paletteId] ?: throw InvalidPgs()
        val frame = PgsRect(0, 0, c.width, c.height)
        val pieces = c.layers.mapNotNull { layer ->
            val obj = objects[layer.id]?.takeIf { it.complete } ?: throw InvalidPgs()
            val bounds = PgsRect(0, 0, obj.width, obj.height)
            val crop = layer.crop ?: bounds
            if (crop.intersect(bounds) != crop) throw InvalidPgs()
            val placed = PgsRect(layer.x, layer.y, crop.width, crop.height)
            val window = if (windows.isEmpty()) frame else windows[layer.window] ?: throw InvalidPgs()
            val visible = placed.intersect(frame)?.intersect(window) ?: return@mapNotNull null
            val srcX = crop.x + visible.x - placed.x
            val srcY = crop.y + visible.y - placed.y
            PgsPiece(obj, visible, srcX, srcY)
        }
        if (pieces.isEmpty()) return null
        val left = pieces.minOf { it.rect.x }
        val top = pieces.minOf { it.rect.y }
        val w = pieces.maxOf { it.rect.right } - left
        val h = pieces.maxOf { it.rect.bottom } - top
        checkDimensions(w, h)
        charge(w * h)
        val pixels = IntArray(w * h)
        for ((obj, rect, srcX, srcY) in pieces) {
            charge(obj.rle.size + obj.width * obj.height)
            val indexes = decodeIndexes(obj)
            for (row in 0 until rect.height) {
                var src = (srcY + row) * obj.width + srcX
                var dst = (rect.y - top + row) * w + rect.x - left
                repeat(rect.width) {
                    pixels[dst] = blend(palette[indexes[src].toInt() and 255], pixels[dst])
                    dst++
                    src++
                }
            }
        }
        return if (pixels.any { (it ushr 24) != 0 }) BitmapSubtitleCue(c.stamp, null, w, h, pixels)
        else null
    }

    private fun decodeIndexes(obj: PgsObject): ByteArray {
        val p = PgsCursor(obj.rle, 0, obj.rle.size)
        val pixels = ByteArray(obj.width * obj.height)
        for (row in 0 until obj.height) {
            var x = 0
            val offset = row * obj.width
            while (true) {
                var color = p.u8()
                var length = 1
                if (color == 0) {
                    val control = p.u8()
                    if (control == 0) break
                    length = control and 0x3f
                    if ((control and 0x40) != 0) length = (length shl 8) or p.u8()
                    if ((control and 0x80) != 0) color = p.u8()
                }
                if (length <= 0 || length > obj.width - x) throw InvalidPgs()
                if (color != 0) pixels.fill(color.toByte(), offset + x, offset + x + length)
                x += length
            }
            if (x != obj.width) throw InvalidPgs()
        }
        if (p.remaining != 0) throw InvalidPgs()
        return pixels
    }

    private fun checkDimensions(w: Int, h: Int) {
        if (w !in 1..4096 || h !in 1..2160 || w.toLong() * h > MAX_IMAGE_PIXELS) throw InvalidPgs()
    }

    private fun charge(amount: Int) {
        work += amount
        if (work > MAX_WORK) throw InvalidPgs()
    }

    private fun blend(over: Int, under: Int): Int {
        val a = over ushr 24
        val b = under ushr 24
        if (a == 0) return under
        if (a == 255 || b == 0) return over
        val weightUnder = b * (255 - a)
        val totalWeight = a * 255 + weightUnder
        fun channel(shift: Int) =
            ((over ushr shift and 255) * a * 255 +
                (under ushr shift and 255) * weightUnder + totalWeight / 2) / totalWeight
        return (((totalWeight + 127) / 255) shl 24) or (channel(16) shl 16) or
            (channel(8) shl 8) or channel(0)
    }

    private companion object {
        const val MAX_INPUT = 32 * 1024 * 1024
        const val MAX_OBJECT_BYTES = 8 * 1024 * 1024
        const val MAX_IMAGE_PIXELS = 4 * 1024 * 1024
        const val MAX_CACHE = 16L * 1024 * 1024
        const val MAX_ALLOCATED = 64L * 1024 * 1024
        const val MAX_WORK = 96L * 1024 * 1024
        const val MAX_RETAINED_PIXELS = 16L * 1024 * 1024
        const val MAX_SEGMENTS = 100_000
        const val MAX_CUES = 1_000
        const val MAX_OBJECTS = 64
    }
}

private class InvalidPgs : RuntimeException(null, null, false, false)
private data class PgsObject(
    val version: Int, val width: Int, val height: Int, val rle: ByteArray,
    var used: Int = 0, var complete: Boolean = false,
)
private data class PgsComposition(
    val stamp: Long, val width: Int, val height: Int, val paletteId: Int,
    val layers: List<PgsLayer>,
)
private data class PgsLayer(val id: Int, val window: Int, val x: Int, val y: Int, val crop: PgsRect?)
private data class PgsPiece(val obj: PgsObject, val rect: PgsRect, val srcX: Int, val srcY: Int)
private data class PgsRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
    fun intersect(other: PgsRect): PgsRect? {
        val left = maxOf(x, other.x)
        val top = maxOf(y, other.y)
        val width = minOf(right, other.right) - left
        val height = minOf(bottom, other.bottom) - top
        return if (width > 0 && height > 0) PgsRect(left, top, width, height) else null
    }
}

private class PgsCursor(val bytes: ByteArray, var pos: Int, val end: Int) {
    val remaining: Int get() = end - pos
    fun u8(): Int {
        if (pos >= end) throw InvalidPgs()
        return bytes[pos++].toInt() and 255
    }
    fun u16(): Int = (u8() shl 8) or u8()
    fun u24(): Int = (u8() shl 16) or u16()
    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
    fun rect(): PgsRect = PgsRect(u16(), u16(), u16(), u16())
    fun copyTo(dst: ByteArray, offset: Int): Int = remaining.also {
        bytes.copyInto(dst, offset, pos, end)
        pos = end
    }
}
