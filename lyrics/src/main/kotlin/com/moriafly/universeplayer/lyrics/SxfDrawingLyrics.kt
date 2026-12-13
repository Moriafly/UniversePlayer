package com.moriafly.universeplayer.lyrics

private val sxfFeatureMode = Regex("""FILE_DESCRIPTION\s*\(\s*\(\s*'SCADEC level2 (feature_mode|AP202_mode)'""", RegexOption.IGNORE_CASE)
private val sxfFeature = Regex("""(?is)/\*SXF\s*#\d+\s*=\s*text_string_feature\s*\(([^*]{1,8192})\)\s*SXF\*/""")
private val apSxfLiteral = Regex("""(?i)^\s*#\d+\s*=\s*TEXT_LITERAL_WITH_EXTENT\s*\('[$][$]SXF_[^']*',\s*'""")
private val stepEscapes = Regex("""\\X([24])\\([A-Fa-f0-9]+)\\X0\\""")
private val sxfPrefix = Regex("""^\s*'([+-]?\d+)'\s*,\s*'([+-]?\d+)'\s*,\s*'([+-]?\d+)'\s*,\s*""")

// SXF geometry is deliberately ignored. The vendor-authored/SCADEC field is only the
// fourth SFC text_string_feature parameter or the second AP202 TEXT_LITERAL_WITH_EXTENT.
// https://ocf.or.jp/pdf/file/SFClib_kinou_siyou1505.pdf
// https://github.com/monozukuri-ai/ezsxf/blob/main/src/features.rs
internal fun readSxfDrawingLyrics(source: String): String? {
    if (!source.trimStart().startsWith("ISO-10303-21;") || "END-ISO-10303-21;" !in source) return null
    val mode = sxfFeatureMode.find(source.take(8192))?.groupValues?.get(1) ?: return null
    val records = if (mode.equals("feature_mode", true)) {
        sxfFeature.findAll(source).mapNotNull { extractSfcText(it.groupValues[1]) }
    } else {
        source.lineSequence().mapNotNull(::readApSxfText).map { string ->
            stepEscapes.replace(string) { block ->
                val width = block.groupValues[1].toInt() * 2
                val hex = block.groupValues[2]
                if (hex.length % width != 0) badLyricProject()
                buildString {
                    hex.chunked(width).forEach { chunk ->
                        val code = chunk.toLong(16)
                        if (code > 0x10ffff || code == 0L) badLyricProject()
                        if (width == 4) append(code.toInt().toChar()) else appendCodePoint(code.toInt())
                    }
                }
            }
        }
    }
    return records.map(String::trim).filter(String::isNotBlank).take(5001).toList()
        .takeIf { it.isNotEmpty() && it.size <= 5000 }?.joinToString("\n")
}

private fun readApSxfText(record: String): String? {
    if (record.length > 16384) return null
    val prefix = apSxfLiteral.find(record) ?: return null
    val result = StringBuilder()
    var at = prefix.range.last + 1
    while (at < record.length) {
        val ch = record[at++]
        if (ch == '\'') {
            if (record.getOrNull(at) == '\'') at++
            else {
                val tail = record.substring(at).trimStart()
                return result.toString().takeIf { tail.startsWith(',') && tail.endsWith(");") }
            }
        }
        result.append(ch)
    }
    return null
}

private fun extractSfcText(params: String): String? {
    val prefix = sxfPrefix.find(params) ?: return null
    val start = prefix.range.last + 1
    val special = params.startsWith("\\'", start)
    val marker = if (special) "\\'" else "'"
    if (!params.startsWith(marker, start)) return null
    val raw = StringBuilder()
    var at = start + marker.length
    var closed = false
    while (at < params.length) {
        if (params.startsWith(marker, at)) {
            if (!special && params.startsWith("''", at)) {
                raw.append('\'')
                at += 2
                continue
            }
            at += marker.length
            closed = true
            break
        }
        raw.append(params[at++])
    }
    if (!closed || !params.substring(at).trimStart().startsWith(',')) return null
    // The remainder is nine quoted numerical parameters (position, size, and rendering flags).
    val tail = params.substring(at).trimStart().drop(1).split(',')
    if (tail.size != 9 || tail.any {
        val value = it.trim()
        value.length < 3 || value.first() != '\'' || value.last() != '\'' ||
            value.substring(1, value.length - 1).toDoubleOrNull()?.isFinite() != true
    }) return null
    return raw.toString()
}
