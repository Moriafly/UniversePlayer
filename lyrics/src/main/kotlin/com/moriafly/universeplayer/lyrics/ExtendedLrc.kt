package com.moriafly.universeplayer.lyrics

import kotlin.math.abs

private val alrcHeader = Regex("""^# Advanced Lyrics File Format \(version:\s*\d+(?:\.\d+)*\)$""", RegexOption.IGNORE_CASE)
private val alrcLine = Regex("""^\[((?:\d{1,4}:)?\d{1,4}:\d{1,2}(?:\.\d{1,3})?)]""")
private val alrcTag = Regex("""<([^<>\n]+)>""")
private val alrcRelative = Regex("""\d{1,6}(?:\.\d{1,3})?""")
private val alrcRuby = Regex("""\{([^{}|]+)\|([^{}]+)}""")
private val alrcOffset = Regex("""(?im)^offset:\s*([+-]?\d{1,8})(?:\s*//[^\r\n]*)?[ \t]*$""")

private val lrcV2Header = Regex("""^\[lrc(?:[ \t]+version)?\s*:\s*2(?:\.\d+)*]$""", RegexOption.IGNORE_CASE)
private val lrcV2Timing = Regex("""<(/?)(\d{1,4}:\d{1,2}(?:\.\d{1,3})?)>""")
private val lrcV2Break = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val lrcV2Annotation = Regex("""</(?:m|t):(?:<br\s*/?>|[^>])*+>""", RegexOption.IGNORE_CASE)
private val lrcV2Markup = Regex("""</?(?:c|m|t|l|b|i|u)(?=[:>])[^<>]*>""", RegexOption.IGNORE_CASE)
private val lrcV2Translation = Regex("""<t:[^<>]+>([^<>]*)</t:([^<>]*)>""", RegexOption.IGNORE_CASE)

private val kuwoKey = Regex("""(?im)^\[kuwo:([0-7]{1,9})][ \t]*$""")
private val kuwoUnit = Regex("""<(-?\d{1,10}),(-?\d{1,10})(?:,-?\d{1,10})?>""")

internal fun detectExtendedLrc(source: String): LyricsFormat? {
    val first = source.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    return when {
        alrcHeader.matches(first) -> LyricsFormat.ALRC
        lrcV2Header.matches(first) -> LyricsFormat.LRCV2
        kuwoKey.containsMatchIn(source) -> LyricsFormat.LRCX
        else -> null
    }
}

internal fun readExtendedLrc(source: String, format: LyricsFormat): List<LyricLine> = when (format) {
    LyricsFormat.ALRC -> readAlrc(source)
    LyricsFormat.LRCV2 -> readLrcV2(source)
    LyricsFormat.LRCX -> readLrcx(source)
    else -> emptyList()
}.sortedBy(LyricLine::timeMillis)

// https://think-songs.com/format — ALRC visible text, timing gaps and ruby readings,
// without interpreting style, signatures or arrangement tags.
private fun readAlrc(source: String): List<LyricLine> {
    val offset = alrcOffset.find(source)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    fun shift(time: Long) = (time + offset).coerceAtLeast(0)
    return source.lineSequence().mapNotNull { raw ->
        val line = raw.substringBefore("//").trim()
        val header = alrcLine.find(line) ?: return@mapNotNull null
        val timestamp = header.groupValues[1]
        val start = if (timestamp.count { it == ':' } == 2) {
            val hours = timestamp.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            val remainder = lrcTime(timestamp.substringAfter(':')) ?: return@mapNotNull null
            if (remainder >= 3_600_000) return@mapNotNull null
            hours * 3_600_000 + remainder
        } else {
            lrcTime(timestamp) ?: return@mapNotNull null
        }
        val readings = mutableListOf<String>()
        val body = alrcRuby.replace(line.substring(header.range.last + 1)) { ruby ->
            alrcTag.replace(ruby.groupValues[2], "").takeIf { it.isNotBlank() }?.let(readings::add)
            ruby.groupValues[1]
        }
        val text = StringBuilder()
        val words = mutableListOf<LyricWord>()
        var cursor = 0
        var wordOffset = 0
        var wordStart = 0L
        var hasTiming = false
        fun flush(end: Long) {
            if (text.length > wordOffset && shift(start + end) > shift(start + wordStart)) {
                words += LyricWord(shift(start + wordStart), wordOffset, text.length, shift(start + end))
            }
            wordOffset = text.length
        }
        for (tag in alrcTag.findAll(body)) {
            text.append(body, cursor, tag.range.first)
            cursor = tag.range.last + 1
            val value = tag.groupValues[1]
            if (!alrcRelative.matches(value)) continue
            val time = value.substringBefore('.').toLong() * 1000 +
                value.substringAfter('.', "").padEnd(3, '0').toLong()
            if (time < wordStart) continue
            hasTiming = true
            flush(time)
            wordStart = time
        }
        text.append(body, cursor, body.length)
        val end = if (text.length > wordOffset) wordStart + 400 else wordStart
        flush(end)
        if (text.isBlank()) return@mapNotNull null
        LyricLine(
            shift(start), text.toString(), if (hasTiming) words else emptyList(),
            readings.takeIf { it.isNotEmpty() }?.let {
                listOf(LyricCompanion(LyricCompanionKind.PRONUNCIATION, it.joinToString(" ")))
            }.orEmpty(),
            if (hasTiming) shift(start + end).takeIf { it > shift(start) } else null,
        )
    }.toList()
}

// https://github.com/marz1877/LRCv2 — synced lyrics only, not chords, pitch or styling.
private fun readLrcV2(source: String): List<LyricLine> = buildList {
    val textWithoutNotes = lrcV2Annotation.replace(source) { match ->
        if (match.value.startsWith("</t:", ignoreCase = true)) match.value else ""
    }
    for (raw in textWithoutNotes.lineSequence()) {
        for (body in lrcV2Break.splitToSequence(raw)) {
            val companions = mutableListOf<LyricCompanion>()
            val lyric = lrcV2Markup.replace(lrcV2Translation.replace(body) { match ->
                match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                    ?.let { companions += LyricCompanion(LyricCompanionKind.TRANSLATION, it) }
                match.groupValues[1]
            }, "").trim()
            val markers = lrcV2Timing.findAll(lyric).toList()
            if (markers.firstOrNull()?.range?.first != 0 || markers.first().groupValues[1].isNotEmpty()) continue
            val start = lrcTime(markers.first().groupValues[2]) ?: continue
            val text = StringBuilder()
            val words = mutableListOf<LyricWord>()
            var from = 0
            var open: Long? = null
            var openOffset = 0
            var end: Long? = null
            for (marker in markers) {
                text.append(lyric, from, marker.range.first)
                from = marker.range.last + 1
                val time = lrcTime(marker.groupValues[2]) ?: continue
                if (marker.groupValues[1].isEmpty()) {
                    open = time
                    openOffset = text.length
                    end = null
                } else {
                    val wordStart = open
                    if (wordStart != null && time > wordStart && text.length > openOffset) {
                        words += LyricWord(wordStart, openOffset, text.length, time)
                        end = time
                    }
                    open = null
                }
            }
            text.append(lyric, from, lyric.length)
            if (text.isNotBlank()) {
                add(LyricLine(start, text.toString(), if (words.size > 1) words else emptyList(), companions,
                    end?.takeIf { from == lyric.length && it > start }))
            }
        }
    }
}

// Decoded Kuwo LRCX arithmetic documented by the LiriQo parser.
private fun readLrcx(source: String): List<LyricLine> {
    val key = kuwoKey.find(source)?.groupValues?.get(1)?.toLongOrNull(8) ?: return emptyList()
    val startDivisor = key / 10 * 2
    val durationDivisor = key % 10 * 2
    if (startDivisor == 0L || durationDivisor == 0L) return emptyList()
    val offset = lrcOffset(source)
    return source.lineSequence().flatMap { raw ->
        val timings = lrcLineTimings(raw)
        val last = timings.lastOrNull() ?: return@flatMap emptySequence()
        val body = raw.substring(last.range.last + 1)
        val markers = kuwoUnit.findAll(body).toList()
        val text = StringBuilder()
        val relativeWords = mutableListOf<LyricWord>()
        text.append(body.substring(0, markers.firstOrNull()?.range?.first ?: body.length))
        for ((index, marker) in markers.withIndex()) {
            val a = marker.groupValues[1].toLong()
            val b = marker.groupValues[2].toLong()
            val start = (abs(a + b) + startDivisor / 2) / startDivisor
            val duration = (abs(a - b) + durationDivisor / 2) / durationDivisor
            val from = text.length
            text.append(body, marker.range.last + 1, markers.getOrNull(index + 1)?.range?.first ?: body.length)
            if (text.length > from && duration > 0) relativeWords += LyricWord(start, from, text.length, start + duration)
        }
        if (text.isBlank()) return@flatMap emptySequence()
        val ordered = relativeWords.zipWithNext().all { (a, b) -> a.timeMillis <= b.timeMillis }
        timings.asSequence().mapNotNull { lrcTime(it.groupValues[1]) }.map { time ->
            val start = (time + offset).coerceAtLeast(0)
            val words = if (ordered) relativeWords.map { word ->
                word.copy(timeMillis = (time + offset + word.timeMillis).coerceAtLeast(0),
                    endMillis = word.endMillis?.let { (time + offset + it).coerceAtLeast(0) })
            }.filter { it.endMillis?.let { end -> end > it.timeMillis } == true } else emptyList()
            LyricLine(start, text.toString(), words, endMillis = words.mapNotNull(LyricWord::endMillis).maxOrNull())
        }
    }.toList()
}
