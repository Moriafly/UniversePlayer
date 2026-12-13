package com.moriafly.universeplayer.lyrics

/**
 * Renders the 300 Hz CD+G subcode stream for local OCR, without requiring its paired audio.
 * Packets redraw tiles several at a time; only a settled, changed foreground becomes a cue.
 */
internal fun decodeCdgSubtitles(bytes: ByteArray): List<BitmapSubtitleCue> =
    CdgLyricRaster(bytes).read()

private class CdgLyricRaster(private val input: ByteArray) {
    private var indices = ByteArray(WIDTH * HEIGHT)
    private var scrollBuffer = ByteArray(WIDTH * HEIGHT)
    private val palette = IntArray(16) { -1 }
    private val opacity = IntArray(16) { 255 }
    private var background = 0
    private var horizontalOffset = 0
    private var verticalOffset = 0
    private var firstDirty = -1
    private var lastDirty = -1
    private var scrollCount = 0
    private var draws = 0
    private var presets = 0
    private var scans = 0
    private var retainedPixels = 0
    private var current: BitmapSubtitleCue? = null
    private val cues = mutableListOf<BitmapSubtitleCue>()

    fun read(): List<BitmapSubtitleCue> {
        if (input.size !in PACKET_SIZE..MAX_INPUT || input.size % PACKET_SIZE != 0) return emptyList()
        val packets = input.size / PACKET_SIZE
        var limit = packets
        for (packet in 0 until packets) {
            val base = packet * PACKET_SIZE
            val command = (byte(base) and 0x3f) == 9
            val op = if (command) byte(base + 1) and 0x3f else 0
            val data = base + 4
            val clear = op == 1 && nibble(data + 1) == 0
            if (firstDirty >= 0 && (packet - lastDirty >= QUIET_PACKETS ||
                    packet - firstDirty >= MAX_REDRAW_PACKETS || clear)
            ) {
                // Never emit a partial redraw that was immediately superseded by an erase.
                if (!clear || packet - firstDirty >= MIN_REDRAW_PACKETS) capture()
                firstDirty = -1
            }
            if (draws >= MAX_DRAWS || presets >= MAX_PRESETS || scrollCount >= MAX_SCROLLS || scans >= MAX_SCANS ||
                cues.size >= MAX_CUES || retainedPixels >= MAX_RETAINED
            ) {
                limit = packet
                break
            }
            when (op) {
                1 -> if (clear) {
                    presets++
                    background = nibble(data)
                    indices.fill(background.toByte())
                    closeAt(packet)
                }
                2 -> {
                    presets++
                    border(nibble(data))
                }
                6, 38 -> if (tile(data, xor = op == 38)) dirty(packet)
                20, 24 -> if (scroll(data, wrap = op == 24)) dirty(packet)
                28 -> {
                    repeat(16) { opacity[it] = 255 - ((byte(data + it) and 0x3f) shl 2) }
                    if (current != null || firstDirty >= 0) dirty(packet)
                }
                30, 31 -> loadPalette(data, if (op == 30) 0 else 8)
            }
        }
        if (firstDirty >= 0 && scans < MAX_SCANS && limit - firstDirty >= MIN_REDRAW_PACKETS) capture()
        closeAt(limit)
        return cues
    }

    private fun dirty(packet: Int) {
        if (firstDirty < 0) firstDirty = packet
        lastDirty = packet
    }

    private fun closeAt(packet: Int) {
        val old = current ?: return
        val end = millis(packet)
        if (end > old.startMillis && cues.size < MAX_CUES &&
            old.pixels.size <= MAX_RETAINED - retainedPixels
        ) {
            cues.add(old.copy(endMillis = end))
            retainedPixels += old.pixels.size
        }
        current = null
    }

    private fun capture() {
        scans++
        val snapshot = foreground(millis(firstDirty))
        val active = current
        if (snapshot != null && active != null &&
            snapshot.width == active.width && snapshot.height == active.height &&
            snapshot.pixels.contentEquals(active.pixels)
        ) return
        closeAt(firstDirty)
        current = snapshot
    }

    private fun foreground(start: Long): BitmapSubtitleCue? {
        val counts = IntArray(16)
        for (y in BORDER_Y until HEIGHT - BORDER_Y) {
            for (x in BORDER_X until WIDTH - BORDER_X) counts[index(x, y)]++
        }
        // Most files use Memory Preset. Also allow a uniformly tile-painted backdrop.
        val dominant = counts.indices.maxBy { counts[it] }
        val backdrop = if (counts[dominant] > counts[background] * 2) dominant else background
        val backdropRgb = palette[backdrop]
        val threshold = 16
        val isForeground = BooleanArray(16) { idx ->
            if (idx == backdrop || opacity[idx] <= threshold) false
            else palette[idx] == -1 || backdropRgb == -1 || palette[idx] != backdropRgb || opacity[backdrop] <= threshold
        }
        var minX = WIDTH
        var minY = HEIGHT
        var maxX = -1
        var maxY = -1
        var ink = 0
        for (y in BORDER_Y until HEIGHT - BORDER_Y) {
            for (x in BORDER_X until WIDTH - BORDER_X) if (isForeground[index(x, y)]) {
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
                ink++
            }
        }
        if (ink < 9 || maxX - minX < 2 || maxY - minY < 4) return null
        val width = maxX - minX + 1 + 2 * PADDING
        val height = maxY - minY + 1 + 2 * PADDING
        if (width * height > MAX_RETAINED - retainedPixels) return null
        val pixels = IntArray(width * height)
        for (y in minY..maxY) for (x in minX..maxX) if (isForeground[index(x, y)]) {
            pixels[(y - minY + PADDING) * width + x - minX + PADDING] = -1
        }
        return BitmapSubtitleCue(start, null, width, height, pixels)
    }

    private fun tile(data: Int, xor: Boolean): Boolean {
        val y0 = (byte(data + 2) and 0x1f) * BORDER_Y + verticalOffset
        val x0 = (byte(data + 3) and 0x3f) * BORDER_X + horizontalOffset
        if (x0 !in 0..WIDTH - BORDER_X || y0 !in 0..HEIGHT - BORDER_Y) return false
        val off = nibble(data)
        val on = nibble(data + 1)
        var changed = false
        draws++
        for (y in 0 until BORDER_Y) {
            val mask = byte(data + 4 + y) and 0x3f
            for (x in 0 until BORDER_X) {
                val pixel = (y0 + y) * WIDTH + x0 + x
                val color = if (mask and (1 shl (BORDER_X - 1 - x)) == 0) off else on
                val old = indices[pixel].toInt()
                val new = if (xor) old xor color else color
                if (new != old) {
                    changed = true
                    indices[pixel] = new.toByte()
                }
            }
        }
        return changed
    }

    private fun scroll(data: Int, wrap: Boolean): Boolean {
        val h = byte(data + 1)
        val v = byte(data + 2)
        val nextH = (h and 7).coerceAtMost(BORDER_X - 1)
        val nextV = (v and 15).coerceAtMost(BORDER_Y - 1)
        fun offset(value: Int, size: Int): Int = when ((value ushr 4) and 3) {
            1 -> size
            2 -> -size
            else -> 0
        }
        val dx = offset(h, BORDER_X) + nextH - horizontalOffset
        val dy = offset(v, BORDER_Y) + verticalOffset - nextV
        horizontalOffset = nextH
        verticalOffset = nextV
        if (dx == 0 && dy == 0) return false
        scrollCount++
        val preset = nibble(data).toByte()
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val sx = x - dx
            val sy = y - dy
            val dst = y * WIDTH + x
            scrollBuffer[dst] = if (sx in 0 until WIDTH && sy in 0 until HEIGHT) {
                indices[sy * WIDTH + sx]
            } else if (wrap) {
                indices[((sy + HEIGHT) % HEIGHT) * WIDTH + (sx + WIDTH) % WIDTH]
            } else preset
        }
        val old = indices
        indices = scrollBuffer
        scrollBuffer = old
        return true
    }

    private fun border(color: Int) {
        for (y in 0 until HEIGHT) {
            val row = y * WIDTH
            val value = color.toByte()
            if (y < BORDER_Y || y >= HEIGHT - BORDER_Y) indices.fill(value, row, row + WIDTH)
            else {
                indices.fill(value, row, row + BORDER_X)
                indices.fill(value, row + WIDTH - BORDER_X, row + WIDTH)
            }
        }
    }

    private fun loadPalette(pos: Int, group: Int) {
        for (i in 0 until 8) {
            val packed = ((byte(pos + 2 * i) and 0x3f) shl 6) or (byte(pos + 2 * i + 1) and 0x3f)
            palette[group + i] = ((packed ushr 8) * 17 shl 16) or
                (((packed ushr 4) and 15) * 17 shl 8) or ((packed and 15) * 17)
        }
    }

    private fun byte(pos: Int) = input[pos].toInt() and 255
    private fun nibble(pos: Int) = byte(pos) and 15
    private fun index(x: Int, y: Int) = indices[y * WIDTH + x].toInt()
    private fun millis(packet: Int) = packet.toLong() * 1000 / 300

    private companion object {
        const val PACKET_SIZE = 24
        const val WIDTH = 300
        const val HEIGHT = 216
        const val BORDER_X = 6
        const val BORDER_Y = 12
        const val PADDING = 4
        const val QUIET_PACKETS = 45
        const val MIN_REDRAW_PACKETS = 24
        const val MAX_REDRAW_PACKETS = 300
        const val MAX_INPUT = 24 * 900_000
        const val MAX_CUES = 1200
        const val MAX_DRAWS = 200_000
        const val MAX_PRESETS = 2000
        const val MAX_SCROLLS = 1500
        const val MAX_SCANS = 1800
        const val MAX_RETAINED = 12_000_000
    }
}
