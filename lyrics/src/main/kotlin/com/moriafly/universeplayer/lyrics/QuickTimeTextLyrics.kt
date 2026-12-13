package com.moriafly.universeplayer.lyrics

private val quickTextHeader = Regex("""^\s*\{QTtext}""", RegexOption.IGNORE_CASE)
private val quickTextClock = Regex("""^\[(\d{1,8}):([0-5]\d):([0-5]\d)(?:\.(\d{1,9}))?]""")
private val quickTextScale = Regex("""\{timeScale\s*:\s*(\d{1,8})\s*}""", RegexOption.IGNORE_CASE)
private val quickTextRelative = Regex("""\{timeStamps\s*:\s*relative\s*}""", RegexOption.IGNORE_CASE)
private val quickTextStyle = Regex("""\{[a-z][a-z-]*(?:\s*:[^{}\n]*)?}""", RegexOption.IGNORE_CASE)

internal fun isQuickTimeText(source: String): Boolean = quickTextHeader.containsMatchIn(source)

internal fun readQuickTimeText(source: String): List<LyricLine> = buildList {
    var scale: Long? = null
    var relative = false
    var current: Long? = null
    val text = StringBuilder()
    fun flush(end: Long?) {
        val start = current ?: return
        val caption = text.toString().trim()
        if (caption.isNotEmpty() && (end == null || end > start)) add(LyricLine(start, caption, endMillis = end))
        text.clear()
    }

    for (raw in source.lineSequence()) {
        val line = raw.trimStart()
        val marker = quickTextClock.find(line)
        if (marker == null) {
            if (current == null) {
                quickTextScale.find(line)?.let { scale = it.groupValues[1].toLong().takeIf { n -> n > 0 } }
                if (quickTextRelative.containsMatchIn(line)) relative = true
            } else {
                text.appendLine(quickTextStyle.replace(raw, ""))
            }
            continue
        }
        val (hours, minutes, seconds, suffix) = marker.destructured
        val divisor = scale ?: if (suffix.isNotEmpty()) "1".padEnd(suffix.length + 1, '0').toLong() else 1
        val fraction = suffix.toLongOrNull() ?: 0
        if (fraction >= divisor) continue
        val time = (hours.toLong() * 3600 + minutes.toLong() * 60 + seconds.toLong()) * 1000 +
            (fraction * 1000 + divisor / 2) / divisor
        val start = if (relative) {
            val previous = current ?: 0
            if (time > Long.MAX_VALUE - previous) continue
            previous + time
        } else time
        if (current?.let { start < it } == true) continue
        flush(start)
        current = start
        quickTextStyle.replace(line.substring(marker.range.last + 1), "").takeIf { it.isNotEmpty() }?.let(text::appendLine)
    }
    flush(null)
}
