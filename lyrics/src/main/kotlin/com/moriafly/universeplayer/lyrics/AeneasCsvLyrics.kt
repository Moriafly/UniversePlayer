package com.moriafly.universeplayer.lyrics

// readbeyond/aeneas syncmap/smfgtabular.py: identifier, begin, end, exported text.
private val aeneasMachineTime = Regex("""(\d{1,9})[.](\d{1,3})""")
private val aeneasHumanTime = Regex("""(\d{1,6}):([0-5]\d):([0-5]\d)[.](\d{1,3})""")

internal fun readAeneasCsvLyrics(source: String, human: Boolean): List<LyricLine> {
    if (source.length !in 1..1_048_576) return emptyList()
    val result = mutableListOf<LyricLine>()
    for (line in source.lineSequence()) {
        if (line.isBlank()) continue
        val row = line.split(',', limit = 4)
        if (row.size != 4 || row[0].isBlank() || row[0].length > 256 || result.size >= 12000) return emptyList()
        val start = aeneasCsvMillis(row[1].trim(), human) ?: return emptyList()
        val end = aeneasCsvMillis(row[2].trim(), human) ?: return emptyList()
        val wrappedText = row[3].trim()
        if (end < start || !wrappedText.startsWith('"') || !wrappedText.endsWith('"') || wrappedText.length < 2) {
            return emptyList()
        }
        // Aeneas surrounds the text but does not CSV-escape embedded quotes.
        val text = wrappedText.substring(1, wrappedText.length - 1)
        if (text.isNotBlank()) result += LyricLine(start, text, endMillis = end)
    }
    return result
}

private fun aeneasCsvMillis(text: String, human: Boolean): Long? = if (human) {
    aeneasHumanTime.matchEntire(text)?.destructured?.let { (h, m, s, f) ->
        ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').toLong()
    }
} else {
    aeneasMachineTime.matchEntire(text)?.destructured?.let { (s, f) ->
        s.toLong() * 1000 + f.padEnd(3, '0').toLong()
    }
}
