package com.moriafly.universeplayer.lyrics

/** Store imported karaoke as editable TTML, preserving syllable bounds instead of guessing them. */
internal fun karaokeImportSource(lines: List<LyricLine>): String? {
    val meaningful = lines.filter { it.text.isNotBlank() }
    if (meaningful.isEmpty()) return null
    if (meaningful.all { it.timeMillis < 0 && it.words.isEmpty() && it.companions.isEmpty() && '\n' !in it.text }) {
        return meaningful.joinToString("\n", transform = LyricLine::text)
    }
    return buildString {
        append("<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div>")
        for (line in meaningful) {
            if (length > 1_048_576) return null
            append("<p")
            timeAttribute("begin", line.timeMillis)
            line.endMillis?.takeIf { it > line.timeMillis }?.let { timeAttribute("end", it) }
            append('>')
            var position = 0
            for (word in line.words.sortedBy(LyricWord::start)) {
                if (word.start < position || word.end <= word.start || word.end > line.text.length ||
                    word.timeMillis < 0
                ) continue
                appendXmlText(line.text, position, word.start)
                append("<span")
                timeAttribute("begin", word.timeMillis)
                word.endMillis?.takeIf { it > word.timeMillis }?.let { timeAttribute("end", it) }
                append('>')
                appendXmlText(line.text, word.start, word.end)
                append("</span>")
                position = word.end
            }
            appendXmlText(line.text, position, line.text.length)
            for (companion in line.companions) {
                val role = when (companion.kind) {
                    LyricCompanionKind.TRANSLATION -> "x-translation"
                    LyricCompanionKind.PRONUNCIATION -> "x-roman"
                    LyricCompanionKind.BACKGROUND -> "x-bg"
                }
                append("<span role=\"").append(role).append("\">")
                appendXmlText(companion.text, 0, companion.text.length)
                append("</span>")
            }
            append("</p>")
        }
        append("</div></body></tt>")
    }.takeIf { it.length <= 1_048_576 }
}

private fun StringBuilder.timeAttribute(name: String, stamp: Long) {
    if (stamp >= 0) append(' ').append(name).append("=\"").append(stamp).append("ms\"")
}

private fun StringBuilder.appendXmlText(source: String, from: Int, to: Int) {
    for (i in from until to) {
        when (val ch = source[i]) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '\n' -> append("<br/>")
            '\t', '\r' -> append(' ')
            else -> if (ch >= ' ' && ch != '\uFFFE' && ch != '\uFFFF') append(ch)
        }
    }
}


/** A machine-generated draft, kept separate from embedded or user-reviewed lyrics. */
fun audioTranscriptionSource(lines: List<LyricLine>): String? =
    karaokeImportSource(lines)?.let { generated ->
        if (generated.startsWith("<tt ")) {
            generated.replaceFirst("<body>", "<head><metadata><desc>Offline transcription draft</desc></metadata></head><body>")
        } else {
            "[by:Offline transcription draft]\n$generated"
        }
    }
