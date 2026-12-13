package com.moriafly.universeplayer.lyrics

import java.util.Locale

private const val ChordSheetChars = 1_048_576
private const val ChordSheetRows = 12_000
private val chordProInline = Regex("""\[([^\[\]\r\n]{1,64})]""")
private val chordProDirective = Regex(
    """^\{\s*([a-z][a-z0-9_-]*)(?:[-+][a-z][a-z0-9_.-]*)?(?:\s*:\s*[^\r\n]*)?\s*}$""",
    RegexOption.IGNORE_CASE,
)
private val bareChord = Regex("""^[A-H](?:[#b♯♭♮])?$""")
private val musicalChord = Regex(
    """^(?:[A-H](?:[#b♯♭♮])?(?:(?i:maj|min|sus|add|omit|no|aug|dim|dom|alt|m)|[0-9+#b♯♭♮()°,øΔº.-]){0,30}+(?:/[A-H](?:[#b♯♭♮])?)?|N\.?C\.?)$""",
)
private val chordWords = Regex("""[\t \u00a0|]+""")
private val isBarNotation = Regex("""^(?::+|%+|/+|[x×][2-9][0-9]?)$""", RegexOption.IGNORE_CASE)
private val isTabNotation = Regex("""^\s*(?:[EADGB][1-6]?)?\s*\|[-0-9xXhHpPbBrRsSvV()\\/|. ~^:*\t]+$""", RegexOption.IGNORE_CASE)
private val chordSection = Regex(
    """^\[(?:intro|verse|pre[- ]?chorus|chorus|bridge|solo|instrumental|interlude|outro|refrain)(?:[ \t]+[a-z0-9]+)?]$""",
    RegexOption.IGNORE_CASE,
)
private val notLyricProject = Regex(
    """^(?:(?:QT|CONFIG|QMAKE_[A-Z_]+|DEFINES|SOURCES|HEADERS|FORMS|INCLUDEPATH|LIBS|TARGET|TEMPLATE|RESOURCES)\s*[-+~*]?=|-[A-Za-z]+\s*\{|(?:load|include|message|contains)\s*\([^)]*\)\s*$)""",
)
private val musicalDirectives = setOf(
    "key", "capo", "time", "tempo", "define", "chord", "start_of_verse", "sov",
    "start_of_chorus", "soc", "chorus", "start_of_bridge", "sob", "start_of_tab", "sot",
    "start_of_grid", "sog", "start_of_abc", "start_of_ly", "start_of_svg",
)
private val chordProMetadata = setOf(
    "title", "t", "subtitle", "st", "artist", "composer", "lyricist", "album", "duration",
    "column_break", "new_page", "comment", "c", "comment_italic", "ci", "comment_box", "cb",
    "end_of_verse", "eov", "end_of_chorus", "eoc", "end_of_bridge", "eob",
)

/** Existing Idolumic CPM importer uses the same ChordPro text syntax. */
internal fun decodeChordProLyrics(source: String): String? = decodeTextChordSheet(source, "cpm")

/**
 * ChordPro syntax and chords-over-lyrics (CRD), projected to untimed voice text.
 * https://www.chordpro.org/chordpro/chordpro-introduction/
 * https://www.chordpro.org/chordpro/chordpro-chords/
 * https://www.chordpro.org/chordpro/using-chordpro/
 */
internal fun decodeTextChordSheet(source: String, extension: String): String? {
    if (source.length !in 1..ChordSheetChars || source.any {
            it < ' ' && it != '\n' && it != '\r' && it != '\t'
        }) return null
    if (extension !in setOf("cho", "chopro", "chordpro", "chord", "pro", "chordtxt", "crd", "cpm")) return null
    val plainAllowed = extension == "chordtxt" || extension == "crd"
    val ambiguous = extension == "chord" || extension == "pro"
    val instrumental = ArrayDeque<String>()
    var chordEvidence = false
    var musicDirectives = 0
    var metadataDirectives = 0
    var pendingBreak = false
    val output = StringBuilder()
    for ((index, original) in source.removePrefix("\uFEFF").lineSequence().withIndex()) {
        if (index >= ChordSheetRows || original.length > 16_384) return null
        val raw = original.trim()
        if (raw.isEmpty()) {
            if (instrumental.isEmpty() && output.isNotEmpty()) pendingBreak = true
            continue
        }
        if (raw.startsWith('#')) continue
        if (ambiguous && notLyricProject.containsMatchIn(raw)) return null
        val match = chordProDirective.matchEntire(raw)
        if (match != null) {
            val name = match.groupValues[1].lowercase(Locale.ROOT)
            val block = instrumentDirective(name)
            if (block != null) {
                if (block.first) {
                    if (instrumental.size >= 8) return null
                    instrumental.addLast(block.second)
                } else {
                    if (instrumental.lastOrNull() != block.second) return null
                    instrumental.removeLast()
                }
            }
            if (name in musicalDirectives) musicDirectives++
            else if (name in chordProMetadata) metadataDirectives++
            continue
        }
        if (instrumental.isNotEmpty() || isTabNotation.matches(raw) || chordSection.matches(raw)) continue
        if (isChordRow(raw)) {
            chordEvidence = true
            continue
        }
        var lineHasChords = false
        val line = chordProInline.replace(raw) { segment ->
            val text = segment.groupValues[1].trim()
            if (musicalChord.matches(text)) {
                lineHasChords = true
                ""
            } else if (text.startsWith('*') && text.length > 1) "" // explicit ChordPro annotation, not lyrics
            else segment.value
        }.trim()
        if (lineHasChords) chordEvidence = true
        if (line.isBlank() || isChordRow(line) || line.none { it.isLetterOrDigit() }) continue
        if (output.isNotEmpty()) output.append(if (pendingBreak) "\n\n" else "\n")
        output.append(line)
        pendingBreak = false
    }
    if (instrumental.isNotEmpty() || output.isEmpty()) return null
    val recognized = when {
        ambiguous -> chordEvidence || musicDirectives > 0 && metadataDirectives > 0 || musicDirectives > 1
        plainAllowed -> true
        else -> chordEvidence || musicDirectives > 0 || metadataDirectives > 0
    }
    return output.toString().takeIf { recognized }
}

private fun isChordRow(line: String): Boolean {
    if (line.length > 2_048) return false
    var notes = 0
    var decorated = '|' in line
    for (token in chordWords.splitToSequence(line)) {
        val chord = token.trim(':', '|', ',')
        if (chord.isEmpty()) continue
        if (isBarNotation.matches(chord)) {
            decorated = true
            continue
        }
        if (!musicalChord.matches(chord)) return false
        if (!bareChord.matches(chord) || chord.length > 1) decorated = true
        if (++notes > 64) return false
    }
    // A one-word lyric such as "A" is not adequate proof on its own.
    return notes >= 2 || notes == 1 && decorated
}

private fun instrumentDirective(name: String): Pair<Boolean, String>? = when (name) {
    "start_of_tab", "sot" -> true to "tab"
    "end_of_tab", "eot" -> false to "tab"
    "start_of_grid", "sog" -> true to "grid"
    "end_of_grid", "eog" -> false to "grid"
    "start_of_abc", "start_of_ly", "start_of_svg" -> true to name.substringAfterLast('_')
    "end_of_abc", "end_of_ly", "end_of_svg" -> false to name.substringAfterLast('_')
    else -> null
}
