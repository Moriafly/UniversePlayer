package com.moriafly.universeplayer.lyrics

private val heading = Regex(""" {0,3}(#{1,6}|={1,6})[ \t]+(.*)""")
private val mdUnderline = Regex(""" {0,3}(=+|-+)[ \t]*""")
private val rstUnderline = Regex("""([=\-~^"'#*+:.])\1+""")
private val mdFence = Regex(""" {0,3}(\x60{3,}|~{3,})(.*)""")
private val mdReference = Regex(""" {0,3}\[[^]\n]+]:\s*.+""")
private val adocMeta = Regex(""":[\w-]+:.*|\[[^]\n]*]|(?:include|video|audio|image|diagram|plantuml)::.*""")
private val adocFence = setOf("----", "....", "++++", "////", "|===")
private val rawHtml = Regex("""(?is)<!--.*?(?:-->|$)|<(script|style|iframe|object)(?:\s[^>]*|)>.*?(?:</\1\s*>|$)""")
private val htmlTag = Regex("""</?[a-zA-Z][\w-]*(?:[ \t][^<>]*)?/?>""")
private val htmlBreak = Regex("""(?i)<br\s*/?>""")
private val mdLink = Regex("""!?\[([^]\n]*)]\([^)\n]*\)|!?\[([^]\n]+)]\[[^]\n]*]""")
private val rstLink = Regex("""\x60([^\x60<]*?)\s*<[^>\n]+>\x60__?|\x60([^\x60]+)\x60__?""")
private val adocLink = Regex("""(?:link:)?(?:https?://|mailto:)[^\s\[]+\[([^]\n]*)]""")
private val mdAutolink = Regex("""<((?:https?://|mailto:)[^<>\s]+)>""")
private val listItem = Regex("""^\s*(?:(?:[-+*]|\d+[.)])\s+)""")
private val adocList = Regex("""^\s*(?:\*+|\.+|-)\s+""")
private val quoteMark = Regex("""^(?: {0,3}>[ \t]?)+""")
private val codeSpan = Regex("""(\x60+)([^\x60\n]+)\1""")
private val emphasis = Regex("""(?<![\p{L}\p{N}\\])(\*{1,3}|_{1,3})(?=\S)([^*_\n]+?)(?<=\S)\1(?![\p{L}\p{N}])""")
private val escapedPunctuation = Regex("""\\([!"#$%&'()*+,\-./:;<=>?@\[\]\\^_\x60{|}~])""")
private val htmlEntity = Regex("""&(?:amp|lt|gt|quot|apos|nbsp);""")
private val htmlEntities = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&apos;" to "'", "&nbsp;" to " ")
private data class DocumentText(val body: String, val title: String? = null)

internal fun decodeDocumentLyrics(source: String, extension: String): String? {
    if (source.length > 1_048_576 || '\u0000' in source ||
        source.lineSequence().any { it.length > 8192 }) return null
    val clean = source.removePrefix("\uFEFF")
    val normalized = when (val format = extension.lowercase().removePrefix(".")) {
        "md", "markdown" -> markupLyrics(clean.replace(rawHtml, ""), "md")
        "rst", "adoc", "asciidoc" -> markupLyrics(clean, if (format == "rst") "rst" else "adoc")
        "tex" -> latexDocument(clean)
        else -> null
    } ?: return null
    val body = normalized.body.trim().takeIf(String::isNotEmpty) ?: return null
    val title = normalized.title?.replace('[', '（')?.replace(']', '）')?.lineSequence()?.joinToString(" ")?.trim()?.take(512)
    return if (title.isNullOrBlank()) body else "[ti:$title]\n$body"
}

private fun markupLyrics(source: String, kind: String): DocumentText {
    val lines = source.lines()
    val body = mutableListOf<String>()
    var title: String? = null
    var fence: String? = null
    var skipIndent: Int? = null
    var i = 0
    while (i < lines.size) {
        val line = lines[i++]
        val row = line.trim()
        val indent = line.indexOfFirst { !it.isWhitespace() }
        val marker = if (kind == "md") mdFence.matchEntire(line) else null
        val opening = fence
        if (opening != null) {
            if (kind != "md" && row == opening || marker != null &&
                marker.groupValues[1].startsWith(opening) && marker.groupValues[2].isBlank()) fence = null
            continue
        }
        if (skipIndent != null) {
            if (indent < 0 || indent > skipIndent) continue
            skipIndent = null
        }
        if (marker != null) {
            fence = marker.groupValues[1]
            continue
        }
        var head: String? = null
        var lyric = line
        when (kind) {
            "md" -> {
                if (mdReference.matches(line)) continue
                if (indent >= 4 && (body.isEmpty() || body.last().isBlank())) {
                    skipIndent = 3
                    continue
                }
                val h = heading.matchEntire(line)?.takeIf { it.groupValues[1].startsWith('#') }
                if (h != null) {
                    lyric = h.groupValues[2].replace(Regex("""[ \t]+#+[ \t]*$"""), "")
                    if (h.groupValues[1] == "#") head = lyric
                } else if (row.isNotBlank() && indent in 0..3 && i < lines.size && mdUnderline.matches(lines[i])) {
                    lyric = row
                    if (lines[i].trimStart().startsWith('=')) head = row
                    ++i
                } else {
                    val compact = row.filterNot(Char::isWhitespace)
                    if (compact.length >= 3 && compact.first() in "-_*" && compact.all { it == compact.first() }) continue
                    lyric = lyric.replace(quoteMark, "").replace(listItem, "")
                }
            }
            "rst" -> {
                if (row == ".." || row.startsWith(".. ")) {
                    skipIndent = indent
                    continue
                }
                if (rstUnderline.matches(row) && i + 1 < lines.size && lines[i].isNotBlank() &&
                    lines[i + 1].trim() == row && row.length >= lines[i].trim().length) {
                    lyric = lines[i].trim()
                    head = lyric
                    i += 2
                } else if (row.isNotEmpty() && i < lines.size && rstUnderline.matches(lines[i].trim()) &&
                    lines[i].trim().length >= row.length) {
                    lyric = row
                    head = row
                    ++i
                } else if (rstUnderline.matches(row)) continue
                else if (row.endsWith("::")) {
                    skipIndent = indent
                    lyric = row.dropLast(1)
                } else lyric = lyric.replace(listItem, "")
            }
            else -> {
                if (row in adocFence) {
                    fence = row
                    continue
                }
                if (row.startsWith("//") || adocMeta.matches(row) || row == "'''" || row == "<<<") continue
                val h = heading.matchEntire(line)?.takeIf { it.groupValues[1].startsWith('=') }
                if (h != null) {
                    lyric = h.groupValues[2]
                    if (h.groupValues[1] == "=") head = lyric
                } else lyric = lyric.replace(adocList, "").removeSuffix(" +")
            }
        }
        if (head != null && title == null && body.none(String::isNotBlank)) title = visibleInline(head, kind)
        else body += visibleInline(lyric, kind)
    }
    return DocumentText(body.joinToString("\n"), title)
}

private fun visibleInline(source: String, kind: String): String {
    val links = when (kind) {
        "md" -> source.replace(mdLink) { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            .replace(mdAutolink) { it.groupValues[1] }.replace(htmlBreak, "\n").replace(htmlTag, "")
        "rst" -> source.replace(rstLink) { it.groupValues[1].ifEmpty { it.groupValues[2] }.trimEnd() }
        else -> source.replace(adocLink) { it.groupValues[1] }
    }
    return links.replace(codeSpan) { it.groupValues[2] }.replace(emphasis) { it.groupValues[2] }
        .replace(escapedPunctuation) { it.groupValues[1] }
        .replace(htmlEntity) { htmlEntities.getValue(it.value) }.trimEnd()
}

private val texBoundary = Regex("""\\(begin|end)\s*\{document}""")
private val texTitle = Regex("""\\title(?![a-zA-Z])\s*""")
private val texCommand = Regex("""[a-zA-Z]+\*?""")
private val texVisible = setOf("text", "textbf", "textit", "emph", "underline", "textnormal", "texttt",
    "textsc", "textrm", "textsf", "mbox", "section", "subsection", "chapter", "paragraph", "centerline")
private val texHidden = setOf("verbatim", "verbatim*", "figure", "figure*", "equation", "equation*", "align",
    "align*", "table", "table*", "comment", "lstlisting", "minted", "displaymath", "math")
private val texRest = setOf("def", "gdef", "edef", "xdef", "let", "catcode", "write", "openout", "read", "special", "csname", "loop")
private val texNewline = setOf("par", "linebreak", "newline", "item")
private data class TexGroup(val text: String, val end: Int)

private fun latexDocument(source: String): DocumentText? {
    val clean = source.lines().joinToString("\n") { line ->
        var escaped = false
        val end = line.indexOfFirst { c ->
            val comment = c == '%' && !escaped
            escaped = if (c == '\\') !escaped else false
            comment
        }
        if (end >= 0) line.substring(0, end) else line
    }
    val start = texBoundary.find(clean)?.takeIf { it.groupValues[1] == "begin" } ?: return null
    val end = texBoundary.find(clean, start.range.last + 1)?.takeIf { it.groupValues[1] == "end" } ?: return null
    val title = texTitle.find(clean.substring(0, start.range.first))?.let { texGroup(clean, it.range.last + 1, '{', '}') }
        ?.let { texText(it.text, 0) }
    return DocumentText(texText(clean.substring(start.range.last + 1, end.range.first), 0), title)
}

private fun texGroup(source: String, from: Int, opening: Char, closing: Char): TexGroup? {
    if (source.getOrNull(from) != opening) return null
    var depth = 1
    var i = from + 1
    while (i < source.length) {
        when (source[i++]) {
            '\\' -> if (i < source.length) ++i
            opening -> if (++depth > 32) return null
            closing -> if (--depth == 0) return TexGroup(source.substring(from + 1, i - 1), i)
        }
    }
    return null
}

private fun texText(source: String, depth: Int): String = buildString {
    if (depth > 12) return@buildString
    var i = 0
    fun horizontalSpace() {
        while (source.getOrNull(i) == ' ' || source.getOrNull(i) == '\t') ++i
    }
    fun skipUntil(marker: String) {
        val end = source.indexOf(marker, i)
        i = if (end >= 0) end + marker.length else source.length
    }
    while (i < source.length) {
        when (val c = source[i++]) {
            '~' -> append(' ')
            '{', '}' -> Unit
            '$' -> if (source.getOrNull(i) == '$') { ++i; skipUntil("$$") } else skipUntil("$")
            '\\' -> {
                val match = texCommand.matchAt(source, i)
                if (match == null) {
                    when (val symbol = source.getOrNull(i++)) {
                        '\\' -> append('\n')
                        '(', '[' -> skipUntil(if (symbol == '(') "\\)" else "\\]")
                        '$', '%', '&', '#', '_', '{', '}', ' ' -> append(symbol)
                        else -> Unit
                    }
                    continue
                }
                val name = match.value.removeSuffix("*")
                i = match.range.last + 1
                if (name == "verb") {
                    val delimiter = source.getOrNull(i++) ?: break
                    val end = source.indexOf(delimiter, i)
                    val newline = source.indexOf('\n', i)
                    if (!delimiter.isWhitespace() && end >= 0 && (newline < 0 || end < newline)) {
                        append(source.substring(i, end))
                        i = end + 1
                    }
                    continue
                }
                if (name in texRest) {
                    skipUntil("\n")
                    continue
                }
                horizontalSpace()
                while (source.getOrNull(i) == '[') {
                    val group = texGroup(source, i, '[', ']') ?: break
                    i = group.end
                    horizontalSpace()
                }
                val group = texGroup(source, i, '{', '}')
                if (name in texNewline) {
                    append('\n')
                } else if (group != null) {
                    i = group.end
                    when {
                        name in texVisible -> append(texText(group.text, depth + 1))
                        name == "href" -> texGroup(source, i, '{', '}')?.let {
                            append(texText(it.text, depth + 1))
                            i = it.end
                        }
                        name == "begin" && group.text in texHidden -> skipUntil("\\end{" + group.text + "}")
                        name == "begin" || name == "end" -> Unit
                        else -> while (source.getOrNull(i) == '{') {
                            i = texGroup(source, i, '{', '}')?.end ?: break
                        }
                    }
                } else if (name == "input" || name == "include") {
                    while (source.getOrNull(i)?.let { !it.isWhitespace() } == true) ++i
                }
            }
            else -> append(c)
        }
    }
}
