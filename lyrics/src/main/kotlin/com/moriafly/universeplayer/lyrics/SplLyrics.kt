package com.moriafly.universeplayer.lyrics

private val splStamp = Regex("""\[(\d{1,3}:\d{1,2}(?:\.\d{1,6})?)]""")
private val splInline = Regex("""\[([0-9]{1,3}:[0-9]{1,2}(?:\.[0-9]{1,6})?)]|<([0-9]{1,3}:[0-9]{1,2}(?:\.[0-9]{1,6})?)>""")
private val awlrcEntry = Regex("""[a-zA-Z0-9_-]+:[a-zA-Z0-9+/]+={0,2}""")
private val awlrcKeys = setOf("lrc", "awlrc", "tlrc", "rlrc")

private fun splTime(value: String): Long? {
    val minutes = value.substringBefore(':').toLongOrNull() ?: return null
    val seconds = value.substringAfter(':').substringBefore('.').toIntOrNull()?.takeIf { it < 60 } ?: return null
    val millis = value.substringAfter('.', "").take(3).padEnd(3, '0').toIntOrNull() ?: return null
    return minutes * 60_000 + seconds * 1000 + millis
}

private fun leadingSplStamps(line: String): List<MatchResult> = buildList {
    var offset = 0
    while (true) {
        val match = splStamp.matchAt(line, offset) ?: break
        add(match)
        offset = match.range.last + 1
    }
}

internal fun looksLikeSpl(source: String): Boolean {
    var preceding: Long? = null
    for (raw in source.lineSequence()) {
        val line = raw.trim()
        val stamps = leadingSplStamps(line)
        val last = stamps.lastOrNull()
        if (last == null) {
            if (line.isEmpty() || (!isAwlrcField(line) && lrcHeader.matches(line))) preceding = null
            continue
        }
        val start = splTime(stamps.first().groupValues[1])
        val body = line.substring(last.range.last + 1).trim()
        if (start != null && body.isEmpty() && stamps.size == 1 && preceding?.let { start > it } == true) return true
        if (start != null && splStamp.containsMatchIn(body)) return true
        if (start != null && stamps.any { it.groupValues[1].substringAfter('.', "").length > 3 }) return true
        preceding = start
    }
    return false
}

private fun isAwlrcField(line: String): Boolean {
    if (!line.startsWith("[awlrc:", ignoreCase = true) || !line.endsWith(']')) return false
    var known = false
    for (entry in line.substring(7, line.lastIndex).splitToSequence(',')) {
        if (!awlrcEntry.matches(entry)) return false
        if (entry.substringBefore(':').lowercase() in awlrcKeys) known = true
    }
    return known
}

internal fun readSpl(source: String): List<LyricLine> {
    val timed = linkedMapOf<Long, LyricLine>()
    val untimed = mutableListOf<LyricLine>()
    val offset = lrcOffset(source)
    fun shifted(time: Long) = (time + offset).coerceAtLeast(0)
    var previous: List<Long> = emptyList()
    var mayAttachTranslation = false
    fun addTranslation(key: Long, text: String) {
        val line = timed.getValue(key)
        val companion = LyricCompanion(LyricCompanionKind.TRANSLATION, text)
        if (companion !in line.companions) timed[key] = line.copy(companions = line.companions + companion)
    }

    for (raw in source.lineSequence()) {
        val line = raw.trim()
        if (isAwlrcField(line)) continue
        val markers = leadingSplStamps(line)
        if (markers.isEmpty()) {
            if (line.isEmpty() || lrcHeader.matches(line)) {
                mayAttachTranslation = false
            } else if (mayAttachTranslation) {
                previous.forEach { addTranslation(it, line) }
            } else {
                untimed += LyricLine(-1, line)
            }
            continue
        }
        val body = line.substring(markers.last().range.last + 1).trim()
        val starts = markers.mapNotNull { splTime(it.groupValues[1]) }
        if (body.isBlank()) {
            starts.singleOrNull()?.let { end ->
                previous.forEach { key ->
                    val prior = timed.getValue(key)
                    if (prior.endMillis == null && end > key &&
                        shifted(end) > (prior.words.lastOrNull()?.timeMillis ?: prior.timeMillis)
                    ) {
                        val words = prior.words.mapIndexed { index, word ->
                            if (index == prior.words.lastIndex && word.endMillis == null) word.copy(endMillis = shifted(end)) else word
                        }
                        timed[key] = prior.copy(words = words, endMillis = shifted(end))
                    }
                }
            }
            previous = emptyList()
            mayAttachTranslation = false
            continue
        }
        previous = starts.mapNotNull { start ->
            val parsed = readSplLine(body, start, ::shifted) ?: return@mapNotNull null
            if (start in timed) addTranslation(start, parsed.text) else timed[start] = parsed
            start
        }.distinct()
        mayAttachTranslation = previous.isNotEmpty()
    }
    return untimed + timed.values.sortedBy(LyricLine::timeMillis)
}

private fun readSplLine(body: String, start: Long, shifted: (Long) -> Long): LyricLine? {
    val last = splStamp.findAll(body).lastOrNull()?.takeIf { it.range.last == body.lastIndex }
    val end = last?.let { splTime(it.groupValues[1]) }?.takeIf { it > start }
    val payload = if (last == null) body else body.substring(0, last.range.first)
    val text = StringBuilder()
    val words = mutableListOf<LyricWord>()
    var cursor = 0
    var wordOffset = 0
    var wordTime = start
    var hasWordMarkers = false
    fun finishWord(until: Long?) {
        val wordStart = shifted(wordTime)
        val wordEnd = until?.let(shifted)
        if (text.length > wordOffset && text.substring(wordOffset).any { !it.isWhitespace() } &&
            (wordEnd == null || wordEnd > wordStart)
        ) {
            words += LyricWord(wordStart, wordOffset, text.length, wordEnd)
        }
        wordOffset = text.length
    }
    for (match in splInline.findAll(payload)) {
        text.append(payload, cursor, match.range.first)
        cursor = match.range.last + 1
        val time = splTime(match.groupValues[1].ifEmpty { match.groupValues[2] }) ?: continue
        if ((time > wordTime || (time == wordTime && text.isEmpty())) && (end == null || time < end)) {
            hasWordMarkers = true
            finishWord(time)
            wordTime = time
        }
    }
    text.append(payload, cursor, payload.length)
    finishWord(end)
    if (text.isBlank()) return null
    return LyricLine(
        shifted(start), text.toString(), if (hasWordMarkers) words else emptyList(),
        endMillis = end?.let(shifted)?.takeIf { it > shifted(start) },
    )
}
