package com.moriafly.universeplayer.lyrics

private val vobSubTimestamp = Regex("""^timestamp:\s*(\d{1,5}):(\d{2}):(\d{2}):(\d{3})\s*,\s*filepos:\s*([0-9a-f]{1,12})\s*$""", RegexOption.IGNORE_CASE)
private val vobSubTrack = Regex("""^id:\s*[^,]+,\s*index:\s*(\d{1,2})\b.*$""", RegexOption.IGNORE_CASE)
private val vobSubDelay = Regex("""^delay:\s*([+-]?)(\d{1,5}):(\d{2}):(\d{2}):(\d{3})\s*$""", RegexOption.IGNORE_CASE)
private val vobSubColor = Regex("[0-9a-fA-F]{6}")

private data class VobSubEntry(val track: Int, val time: Long, val offset: Int)

// DVD VobSub: select one language and decode DVD SPUs from the paired MPEG-PS file.
internal fun decodeVobSubSubtitles(index: String, data: ByteArray): List<BitmapSubtitleCue> {
    if (index.length > 2_000_000 || data.size > 64 * 1024 * 1024 ||
        !index.trimStart('\uFEFF').startsWith("# VobSub index file", ignoreCase = true)
    ) return emptyList()
    var preferredTrack: Int? = null
    var track = -1
    var delay = 0L
    var palette: IntArray? = null
    val entries = mutableListOf<VobSubEntry>()
    for (raw in index.lineSequence()) {
        val line = raw.trim()
        when {
            line.startsWith("palette:", true) -> {
                val parts = line.substringAfter(':').split(',').map(String::trim)
                if (parts.size == 16 && parts.all(vobSubColor::matches)) {
                    palette = IntArray(16) { parts[it].toInt(16) }
                }
            }
            line.startsWith("langidx:", true) ->
                preferredTrack = line.substringAfter(':').trim().toIntOrNull()?.takeIf { it in 0..31 }
            line.startsWith("id:", true) ->
                track = vobSubTrack.matchEntire(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?.takeIf { it in 0..31 } ?: -1
            line.startsWith("delay:", true) -> {
                val values = vobSubDelay.matchEntire(line)?.groupValues ?: continue
                val offset = ((values[2].toLong() * 60 + values[3].toInt()) * 60 + values[4].toInt()) * 1000 + values[5].toInt()
                delay = if (values[1] == "-") -offset else offset
            }
            line.startsWith("timestamp:", true) && track >= 0 && entries.size < 8192 -> {
                val values = vobSubTimestamp.matchEntire(line)?.groupValues ?: continue
                val minutes = values[2].toInt()
                val seconds = values[3].toInt()
                if (minutes >= 60 || seconds >= 60) continue
                val offset = values[5].toLong(16)
                if (offset >= data.size) continue
                val time = ((values[1].toLong() * 60 + minutes) * 60 + seconds) * 1000 + values[4].toInt()
                entries += VobSubEntry(track, time + delay, offset.toInt())
            }
        }
    }
    val colors = palette ?: return emptyList()
    val selected = preferredTrack?.takeIf { wanted -> entries.any { it.track == wanted } }
        ?: entries.firstOrNull()?.track ?: return emptyList()
    val selectedEntries = entries.filter { it.track == selected }.distinct()
    val nextOffset = selectedEntries.map { it.offset }.distinct().sorted().zipWithNext().toMap()
    // Allocate at most 8 million output pixels across one import.
    var pixelBudget = 8_000_000
    return buildList {
        for (entry in selectedEntries.sortedBy { it.time }.take(1024)) {
            if (pixelBudget == 0 || size >= 512) break
            val packet = readVobSubSpu(data, entry.offset, nextOffset[entry.offset] ?: data.size, 0x20 + selected) ?: continue
            val cue = renderVobSubSpu(packet, colors, entry.time, pixelBudget) ?: continue
            pixelBudget -= cue.pixels.size
            add(cue)
        }
    }
}

private fun ByteArray.vobU8(offset: Int): Int = this[offset].toInt() and 0xff
private fun ByteArray.vobU16(offset: Int): Int = (vobU8(offset) shl 8) or vobU8(offset + 1)

private fun readVobSubSpu(data: ByteArray, offset: Int, stopOffset: Int, stream: Int): ByteArray? {
    var pos = offset
    val limit = minOf(stopOffset, offset + 256 * 1024)
    var size = 0
    var written = 0
    var packet: ByteArray? = null
    // Normal VobSub offsets point at a pack or private stream start, not arbitrary bytes.
    while (pos + 4 <= limit) {
        if (data.vobU8(pos) != 0 || data.vobU8(pos + 1) != 0 || data.vobU8(pos + 2) != 1) return null
        val code = data.vobU8(pos + 3)
        if (code == 0xb9) return null
        if (code == 0xba) {
            if (pos + 5 > limit) return null
            val type = data.vobU8(pos + 4)
            pos += when {
                type and 0xc0 == 0x40 && pos + 14 <= limit -> 14 + (data.vobU8(pos + 13) and 7)
                type and 0xf0 == 0x20 -> 12
                else -> return null
            }
            continue
        }
        if (code < 0xbb || pos + 6 > limit) return null
        val end = pos + 6 + data.vobU16(pos + 4)
        if (end > limit) return null
        if (code == 0xbd) {
            var payload = vobSubPesData(data, pos + 6, end) ?: return null
            if (payload < end && data.vobU8(payload++) == stream) {
                if (packet == null) {
                    if (end - payload < 2) return null
                    size = data.vobU16(payload)
                    if (size < 8) return null
                    packet = ByteArray(size)
                }
                val copy = minOf(size - written, end - payload)
                data.copyInto(packet, written, payload, payload + copy)
                written += copy
                if (written == size) return packet
            }
        }
        pos = end
    }
    return null
}

private fun vobSubPesData(data: ByteArray, start: Int, end: Int): Int? {
    if (start >= end) return null
    if (data.vobU8(start) and 0xc0 == 0x80) {
        if (start + 3 > end) return null
        return (start + 3 + data.vobU8(start + 2)).takeIf { it <= end }
    }
    var pos = start
    while (pos < end && data.vobU8(pos) == 0xff) pos++
    if (pos >= end) return null
    if (data.vobU8(pos) and 0xc0 == 0x40) pos += 2
    if (pos >= end) return null
    pos += when (data.vobU8(pos) and 0xf0) {
        0x20 -> 5
        0x30 -> 10
        else -> if (data.vobU8(pos) == 0x0f) 1 else return null
    }
    return pos.takeIf { it <= end }
}

private data class VobSubRaster(
    val width: Int,
    val height: Int,
    val mapping: Int,
    val alpha: Int,
    val even: Int,
    val odd: Int
)

internal fun readEmbeddedDvdSpu(data: ByteArray, time: Long, budget: Int): BitmapSubtitleCue? {
    if (data.size !in 9..65535 || data.vobU16(0) != data.size || time < 0) return null
    return renderVobSubSpu(data, null, time, budget)
}

private val dvdOcrColors = intArrayOf(0x000000, 0xffffff, 0x404040, 0xb0b0b0)

private fun renderVobSubSpu(data: ByteArray, palette: IntArray?, time: Long, budget: Int): BitmapSubtitleCue? {
    val control = data.vobU16(2)
    if (control !in 4..(data.size - 5)) return null
    var seq = control
    var start: Long? = null
    var stop: Long? = null
    var width = 0
    var height = 0
    var mapping = 0
    var alpha = 0
    var even = -1
    var odd = -1
    var raster: VobSubRaster? = null
    for (iteration in 0 until 64) {
        if (seq + 5 > data.size) return null
        val eventTime = time + data.vobU16(seq).toLong() * 1024 / 90
        val next = data.vobU16(seq + 2)
        if (next != seq && next !in (seq + 5)..(data.size - 5)) return null
        val end = if (next == seq) data.size else next
        var pos = seq + 4
        while (pos < end && data.vobU8(pos) != 0xff) {
            val command = data.vobU8(pos++)
            val length = when (command) {
                0x00, 0x01, 0x02 -> 0
                0x03, 0x04 -> 2
                0x05 -> 6
                0x06 -> 4
                // CHG_COLCON per-region palette effects and HD DVD commands are not decoded.
                else -> return null
            }
            if (pos + length > end) return null
            when (command) {
                0x00, 0x01 -> if (start == null) start = eventTime
                0x02 -> if (stop == null) stop = eventTime
                0x03 -> mapping = data.vobU16(pos)
                0x04 -> alpha = data.vobU16(pos)
                0x05 -> {
                    width = (data.vobU16(pos + 1) and 0xfff) - (data.vobU16(pos) shr 4) + 1
                    height = (data.vobU16(pos + 4) and 0xfff) - (data.vobU16(pos + 3) shr 4) + 1
                }
                0x06 -> {
                    even = data.vobU16(pos)
                    odd = data.vobU16(pos + 2)
                }
            }
            pos += length
        }
        if (pos >= end) return null
        // Take the first visible display state, not later fade-out control settings.
        if (raster == null && start != null && width > 0 && height > 0 && alpha != 0 && even >= 4) {
            raster = VobSubRaster(width, height, mapping, alpha, even, odd)
        }
        if (next == seq) break
        seq = next
        if (iteration == 63) return null
    }
    val signedStart = start ?: return null
    if (stop != null && stop <= 0) return null
    val displayStart = signedStart.coerceAtLeast(0)
    val image = raster ?: return null
    width = image.width
    height = image.height
    mapping = image.mapping
    alpha = image.alpha
    even = image.even
    odd = image.odd
    if (width !in 1..1024 || height !in 1..640 || width * height > budget ||
        alpha == 0 || even !in 4 until control || (height > 1 && odd !in 4 until control)
    ) return null
    val pixels = IntArray(width * height)
    val colors = IntArray(4) { code ->
        val shift = code * 4
        ((alpha shr shift and 15) * 17 shl 24) or (palette?.get(mapping shr shift and 15) ?: dvdOcrColors[code])
    }
    val fields = intArrayOf(even * 2, odd * 2)
    val limit = control * 2
    for (row in 0 until height) {
        val field = row and 1
        var nibble = fields[field]
        var x = 0
        while (x < width) {
            var code = 0
            var threshold = 1
            while (threshold <= 64 && code < threshold) {
                if (nibble >= limit) return null
                val byte = data.vobU8(nibble / 2)
                code = (code shl 4) or (if (nibble and 1 == 0) byte shr 4 else byte and 15)
                nibble++
                threshold = threshold shl 2
            }
            val run = if (code < 4) width - x else code shr 2
            if (run > width - x) return null
            val pixel = row * width + x
            pixels.fill(colors[code and 3], pixel, pixel + run)
            x += run
        }
        fields[field] = (nibble + 1) and -2
    }
    return BitmapSubtitleCue(displayStart, stop?.takeIf { it > displayStart }, width, height, pixels)
}
