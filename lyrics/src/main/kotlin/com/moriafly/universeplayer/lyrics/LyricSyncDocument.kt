package com.moriafly.universeplayer.lyrics

import java.util.Locale

data class LyricSyncRow(
    val lineIndex: Int,
    val text: String,
    val timestamps: List<Long>,
)

class LyricSyncDocument(source: String) {
    private val rawLines = source.lineSequence().toList()
    private val offset = lrcOffset(source)
    val rows = rawLines.mapIndexedNotNull { index, line ->
        val markers = lrcLineTimings(line)
        val times = markers.mapNotNull { lrcTime(it.groupValues[1]) }
        val body = if (times.isEmpty()) line else line.substring(markers.last().range.last + 1)
        if (lrcHeader.matches(body.trim())) return@mapIndexedNotNull null
        val text = lrcWordTiming.replace(body, "").trim()
        if (text.isBlank()) null else LyricSyncRow(index, text, times)
    }

    fun firstTime(row: LyricSyncRow): Long? = row.timestamps.firstOrNull()?.let { (it + offset).coerceAtLeast(0) }

    /**
     * Move a repeated line as a unit. Rows sharing one of its timestamps include translations
     * and use the same shift, so word timing and same-time translations stay attached.
     */
    fun stamp(row: LyricSyncRow, positionMillis: Long): String? {
        val requested = positionMillis - offset
        if (requested !in 0..MAX_LRC_TIME) return null
        val original = row.timestamps.toSet()
        val shift = requested - (row.timestamps.firstOrNull() ?: requested)
        val affected = rows.filter { it.lineIndex == row.lineIndex || it.timestamps.any(original::contains) }
        val affectedLines = affected.mapTo(mutableSetOf(), LyricSyncRow::lineIndex)
        val occupied = rows.asSequence().filterNot { it.lineIndex in affectedLines }.flatMap { it.timestamps }.toSet()
        val updated = mutableMapOf<Int, String>()
        for (line in affected) {
            val markers = lrcLineTimings(rawLines[line.lineIndex])
            val body = if (markers.isEmpty()) rawLines[line.lineIndex] else {
                rawLines[line.lineIndex].substring(markers.last().range.last + 1)
            }
            val times = if (line.timestamps.isEmpty()) listOf(requested) else line.timestamps.map { it + shift }
            if (times.any { it !in 0..MAX_LRC_TIME || it in occupied }) return null
            var validWords = true
            val shifted = lrcWordTiming.replace(body) { marker ->
                val time = lrcTime(marker.groupValues[1]) ?: return@replace marker.value
                val next = time + shift
                if (next !in 0..MAX_LRC_TIME) validWords = false
                "<${formatLrcTime(next.coerceIn(0, MAX_LRC_TIME))}>"
            }
            if (!validWords) return null
            updated[line.lineIndex] = times.joinToString("") { "[${formatLrcTime(it)}]" } + shifted
        }
        return rawLines.mapIndexed { index, line -> updated[index] ?: line }.joinToString("\n")
    }

    fun clear(row: LyricSyncRow): String {
        if (row.timestamps.isEmpty()) return rawLines.joinToString("\n")
        val original = row.timestamps.toSet()
        val affected = rows.filter { it.timestamps.any(original::contains) }
            .associate { line ->
                val raw = rawLines[line.lineIndex]
                val body = raw.substring(lrcLineTimings(raw).last().range.last + 1)
                val remaining = line.timestamps.filterNot(original::contains)
                val text = if (remaining.isEmpty()) lrcWordTiming.replace(body, "") else {
                    val shift = remaining.first() - line.timestamps.first()
                    val shifted = lrcWordTiming.replace(body) { marker ->
                        val time = lrcTime(marker.groupValues[1]) ?: return@replace marker.value
                        "<${formatLrcTime((time + shift).coerceIn(0, MAX_LRC_TIME))}>"
                    }
                    remaining.joinToString("") { "[${formatLrcTime(it)}]" } + shifted
                }
                line.lineIndex to text
            }
        return rawLines.mapIndexed { index, line -> affected[index] ?: line }.joinToString("\n")
    }
}

private const val MAX_LRC_TIME = 86_459_999L

fun formatLrcTime(millis: Long): String =
    String.format(Locale.ROOT, "%02d:%02d.%03d", millis / 60_000, millis / 1000 % 60, millis % 1000)
