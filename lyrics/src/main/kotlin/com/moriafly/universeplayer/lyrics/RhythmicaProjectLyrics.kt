package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.Charset

private const val MAX_RLF_CELLS = 50_000

private data class HspLyricVariable(val at: Int, val end: Int, val type: Int, val dims: IntArray)
/*
 * RhythmicaLyrics v6.4 author source, @RhythmicaLyrics.hsp, reads/writes named values
 * with hspda's vsave_put in *hensu_Hozon / *hensu_Load:
 * https://suwa.pupu.jp/data/RhythmicaLyrics_v64_SOURCE.zip
 * OpenHSP wire format: HSP3VARFILEHED, HSP3VARFILEDATA, varsave_put_flexstorage:
 * https://github.com/onitama/OpenHSP/blob/master/src/plugins/win32/hspda/Hspda.cpp
 * We only examine the named lyric grids and never restore runtime pointers, labels, modules, or code.
 */
internal fun readRhythmicaLyrics(bytes: ByteArray): List<LyricLine> {
    if (bytes.size < 16 || !bytes.projectMatch(0, "hspv") || bytes.projectU32(4) != 0x1000L) return emptyList()
    val count = bytes.projectU32(8).takeIf { it in 4..256 }?.toInt() ?: return emptyList()
    val data = bytes.projectU32(12).takeIf { it in 16..bytes.size.toLong() }?.toInt() ?: return emptyList()
    val recordWidth = (data - 16) / count
    // HSP Win32 and Win64 differ only in the ignored PVal pointer/alignment fields and support flags.
    if (recordWidth !in setOf(64, 80) || data != 16 + count * recordWidth) return emptyList()
    val selected = setOf("mojitan", "mojisu", "t_jikan", "noin")
    val variables = mutableMapOf<String, HspLyricVariable>()
    var past = data
    repeat(count) { index ->
        val block = 16 + index * recordWidth
        val labelOffset = bytes.projectU32(block)
        val offset = bytes.projectU32(block + 4)
        val end = if (index + 1 < count) bytes.projectU32(block + recordWidth) else bytes.size - data.toLong()
        if (labelOffset > bytes.size - data || offset > bytes.size - data || end > bytes.size - data ||
            offset <= labelOffset || end < offset || data + labelOffset < past ||
            offset - labelOffset > 257 || bytes[data + offset.toInt() - 1] != 0.toByte()
        ) badLyricProject()
        if (bytes.projectU32(block + 8) != 0L || bytes.projectU32(block + 12) != 0L) badLyricProject()
        val name = bytes.copyOfRange(data + labelOffset.toInt(), data + offset.toInt() - 1)
            .decodeToString(throwOnInvalidSequence = true).lowercase()
        if (name in selected) {
            val type = bytes.projectU16(block + 16)
            val dims = IntArray(4) { i ->
                bytes.projectU32(block + 24 + i * 4).takeIf { it <= MAX_RLF_CELLS }?.toInt() ?: badLyricProject()
            }
            val parsed = HspLyricVariable(data + offset.toInt(), data + end.toInt(), type, dims)
            if (variables.put(name, parsed) != null) badLyricProject()
        }
        past = data + end.toInt()
    }
    fun intGrid(name: String): Pair<HspLyricVariable, IntArray> {
        val v = variables[name]?.takeIf { it.type == 4 } ?: badLyricProject()
        val length = hspCells(v)
        if (v.end - v.at != length * 4) badLyricProject()
        return v to IntArray(length) { bytes.projectU32(v.at + it * 4).toInt() }
    }
    val textVar = variables["mojitan"]?.takeIf { it.type == 2 && it.dims[1] > 0 } ?: return emptyList()
    val (timing, starts) = intGrid("t_jikan")
    val (_, widths) = intGrid("mojisu")
    val (_, rowMaximum) = intGrid("noin")
    val rowCount = rowMaximum.singleOrNull()?.let { if (it in 0..4999) it + 1 else null } ?: return emptyList()
    if (rowCount > textVar.dims[0] || rowCount > widths.size || rowCount > timing.dims[1]) return emptyList()
    val japanese = Charset.forName("windows-31j")
    var at = textVar.at
    val chars = Array(hspCells(textVar)) {
        if (textVar.end - at < 8 || bytes.projectU32(at) != 0x55aa0000L) badLyricProject()
        val n = bytes.projectU32(at + 4).takeIf { it in 1..(textVar.end - at - 8).toLong() }?.toInt() ?: badLyricProject()
        val raw = at + 8
        at = raw + n
        var stop = raw
        while (stop < at && bytes[stop] != 0.toByte()) stop++
        if (stop == at || stop - raw > 512) badLyricProject()
        when {
            raw == stop -> ""
            bytes[raw] == 26.toByte() -> " "
            bytes[raw] == 17.toByte() -> decodeRhythmicaUnicode(bytes, raw + 1, stop)
            else -> japanese.newDecoder().decode(ByteBuffer.wrap(bytes, raw, stop - raw)).toString()
        }
    }
    if (at != textVar.end) return emptyList()
    val output = ArrayList<LyricLine>()
    var totalText = 0
    repeat(rowCount) { row ->
        val columns = widths[row] + 1
        if (columns !in 1..textVar.dims[1] || columns > timing.dims[0]) badLyricProject()
        val text = StringBuilder()
        val markers = mutableListOf<Pair<Int, Long>>()
        var end: Long? = null
        for (col in 0 until columns) {
            val piece = chars[row + textVar.dims[0] * col]
            val time = starts[col + timing.dims[0] * row].takeIf { it > 0 }?.let { if (it == 1) 0L else it.toLong() * 10 }
            if (piece == "\n" || piece == "\r\n") {
                if (time != null) end = time
                break
            }
            if (time != null) {
                if (markers.lastOrNull()?.first == text.length) markers.removeAt(markers.lastIndex)
                markers += text.length to time
            }
            text.append(piece)
        }
        if (text.isBlank()) return@repeat
        totalText += text.length
        if (totalText > 1_048_576) badLyricProject()
        val marks = markers.filter { it.first < text.length }
        val words = marks.mapIndexed { index, (offset, start) ->
            val next = marks.getOrNull(index + 1)
            LyricWord(start, offset, next?.first ?: text.length, (next?.second ?: end)?.takeIf { it > start })
        }
        val first = marks.firstOrNull()?.second ?: -1L
        output += LyricLine(first, text.toString(), words, endMillis = end?.takeIf { first >= 0 && it > first })
    }
    return output
}

private fun hspCells(v: HspLyricVariable): Int {
    var cells = 1L
    var stopped = false
    for (d in v.dims) {
        if (d == 0) stopped = true
        else {
            if (stopped) badLyricProject()
            cells *= d
            if (cells > MAX_RLF_CELLS) badLyricProject()
        }
    }
    return cells.toInt()
}

private fun decodeRhythmicaUnicode(bytes: ByteArray, from: Int, to: Int): String {
    val code = bytes.copyOfRange(from, to).decodeToString()
    if (!Regex("""\$[0-9A-Fa-f]{4}(?:[0-9A-Fa-f]{4})?""").matches(code)) badLyricProject()
    val left = code.substring(1, 5).toInt(16).toChar()
    if (code.length == 5) {
        if (left.isSurrogate() || left == '\u0000') badLyricProject()
        return left.toString()
    }
    val right = code.substring(5).toInt(16).toChar()
    if (!left.isHighSurrogate() || !right.isLowSurrogate()) badLyricProject()
    return "$left$right"
}
