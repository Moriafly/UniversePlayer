package com.moriafly.universeplayer.lyrics

// https://www.chordpro.org/chordpro/chordpro-introduction/
private val chordProMark = Regex("""\[(?:[A-G](?:[#b♯♭])?[\w#b♯♭()+°øΔ♮.-]*(?:/[A-G](?:[#b♯♭])?)?|N[.]?C[.]?)\]""")
private val chordProDirective = Regex("""^\{\s*([a-z][a-z0-9_-]*)(?:\s*:\s*[^}]*)?\s*}$""", RegexOption.IGNORE_CASE)
private val chordProEvidence = setOf(
    "title", "t", "subtitle", "st", "artist", "start_of_verse", "sov", "start_of_chorus",
    "soc", "end_of_verse", "eov", "end_of_chorus", "eoc", "key", "capo",
)

internal fun decodeChordProLyrics(source: String): String? {
    if (source.length !in 1..1_048_576) return null
    var recognized = false
    var instrument = false
    val rows = mutableListOf<String>()
    for (raw in source.lineSequence()) {
        if (raw.length > 16_384 || rows.size >= 12000) return null
        val line = raw.trim()
        if (line.isBlank() || line.startsWith('#')) continue
        val directive = chordProDirective.matchEntire(line)
        if (directive != null) {
            when (val name = directive.groupValues[1].lowercase()) {
                "start_of_tab", "sot", "start_of_grid", "sog" -> instrument = true
                "end_of_tab", "eot", "end_of_grid", "eog" -> instrument = false
                else -> if (name in chordProEvidence) recognized = true
            }
            continue
        }
        if (instrument) continue
        if (chordProMark.containsMatchIn(line)) recognized = true
        val stripped = chordProMark.replace(line, "").trim()
        if (stripped.isNotEmpty()) rows += stripped
    }
    return rows.takeIf { recognized && it.isNotEmpty() }?.joinToString("\n")
}
