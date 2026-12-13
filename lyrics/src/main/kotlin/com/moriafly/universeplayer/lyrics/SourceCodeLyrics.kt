package com.moriafly.universeplayer.lyrics

internal val sourceCodeLyricExtensions = setOf("c", "cpp", "h", "rs", "py", "java", "kt", "go", "swift", "lua")

/** A bounded lexical extraction, not an interpreter. Keep source order and never evaluate literals. */
internal fun decodeSourceCodeLyrics(source: String, extension: String): String? =
    SourceLyricScanner(source, extension).read()

private class SourceLyricScanner(input: String, private val language: String) {
    private val source = input.replace("\r\n", "\n").replace('\r', '\n')
    private val cFamily = language in setOf("c", "cpp", "h")
    private val output = StringBuilder()
    private var i = 0
    private var lineStart = true

    fun read(): String? {
        while (i < source.length && output.length < 1_048_576) {
            val ch = source[i]
            val firstOnLine = lineStart
            if (ch == '\n') {
                lineStart = true
                i++
                continue
            }
            if (ch.isWhitespace()) {
                i++
                continue
            }
            lineStart = false
            when {
                cFamily && firstOnLine && ch == '#' -> cDirective()
                language == "py" && ch == '#' -> lineComment(1)
                language == "lua" && at("--") -> {
                    i += 2
                    val closer = luaDelimiter()
                    if (closer == null) lineComment(0) else delimited(closer, comment = true)
                }
                language == "lua" && ch == '[' -> {
                    val closer = luaDelimiter()
                    if (closer == null) i++ else delimited(closer)
                }
                language != "lua" && language != "py" && at("//") -> lineComment(2)
                language != "lua" && language != "py" && at("/*") -> blockComment()
                cFamily && firstOnLine && listOf("import ", "export import ", "module ", "export module ").any { at(it) } ->
                    skipDirective()
                language in setOf("java", "kt", "swift", "go") && firstOnLine &&
                    (at("import ") || at("import\t")) -> skipImport()
                language == "go" && ch == '`' -> {
                    i++
                    delimited("`")
                }
                ch.isLetter() || ch == '_' -> identifier()
                language == "swift" && ch == '#' -> swiftRaw()
                ch == '"' || ch == '\'' -> quoted()
                else -> i++
            }
        }
        return output.toString().trimEnd().takeIf(String::isNotEmpty)
    }

    private fun at(token: String): Boolean = source.startsWith(token, i)

    private fun emit(fragment: String, comment: Boolean = false) {
        fragment.lineSequence().forEach { raw ->
            var line = raw.trim()
            if (comment) {
                line = line.trimStart('*', '/', '-', '#').trim()
                if (line.startsWith('!')) line = line.drop(1).trimStart()
            }
            // Exclude control characters without dropping a whole verse for one bad escape.
            if (line.any(Char::isLetterOrDigit) && output.length + line.length + 1 <= 1_048_576) {
                line.forEach { if (it == '\t' || it >= ' ' && it != '\u007f') output.append(it) }
                output.append('\n')
            }
        }
    }

    private fun lineComment(prefix: Int) {
        val start = i + prefix
        i = source.indexOf('\n', start).takeIf { it >= 0 } ?: source.length
        val content = source.substring(start, i).trim()
        if (!(prefix == 1 && (content.startsWith('!') || encodingDeclaration.containsMatchIn(content)))) {
            emit(content, comment = true)
        }
    }

    private fun cDirective() {
        i++
        while (source.getOrNull(i) == ' ' || source.getOrNull(i) == '\t') i++
        // A quoted include target is not a lyric; a string-valued macro can be.
        if (!at("define") || source.getOrNull(i + 6) !in listOf(' ', '\t')) skipDirective()
    }

    private fun skipDirective() {
        while (true) {
            val end = source.indexOf('\n', i).takeIf { it >= 0 } ?: source.length
            i = end
            if (end == source.length || source.getOrNull(end - 1) != '\\') return
            i++
        }
    }

    private fun skipImport() {
        if (language == "go") {
            i += "import".length
            while (source.getOrNull(i) in listOf(' ', '\t')) i++
            if (source.getOrNull(i) == '(') {
                // Consume the block while ignoring parentheses in paths/comments.
                i++
                while (i < source.length && source[i] != ')') {
                    when {
                        at("//") -> { i = source.indexOf('\n', i).takeIf { it >= 0 } ?: source.length }
                        source[i] == '"' -> quoted(collect = false)
                        source[i] == '`' -> { i++; delimited("`", collect = false) }
                        else -> i++
                    }
                }
                if (i < source.length) i++
                return
            }
        }
        if (language == "java") {
            // Java allows an import and the next declaration on the same line.
            while (i < source.length && source[i] != '\n') {
                if (source[i++] == ';') return
            }
        } else {
            skipDirective()
        }
    }

    private fun blockComment() {
        val nesting = language in setOf("rs", "kt", "swift")
        var level = 1
        i += 2
        val start = i
        while (i < source.length) {
            if (at("*/")) {
                level--
                if (level == 0) {
                    emit(source.substring(start, i), comment = true)
                    i += 2
                    return
                }
                i += 2
            } else if (nesting && at("/*")) {
                level++
                i += 2
            } else {
                i++
            }
        }
    }

    private fun delimited(close: String, collect: Boolean = true, comment: Boolean = false) {
        val end = source.indexOf(close, i)
        if (end < 0) {
            i = source.length
            return
        }
        if (collect) emit(source.substring(i, end), comment)
        i = end + close.length
    }

    private fun luaDelimiter(): String? {
        if (!at("[")) return null
        var end = i + 1
        while (source.getOrNull(end) == '=') end++
        if (source.getOrNull(end) != '[') return null
        val close = "]" + source.substring(i + 1, end) + "]"
        i = end + 1
        return close
    }

    private fun swiftRaw() {
        val start = i
        while (source.getOrNull(i) == '#') i++
        val hashes = source.substring(start, i)
        val quotes = when {
            at("\"\"\"") -> "\"\"\""
            at("\"") -> "\""
            else -> return
        }
        i += quotes.length
        delimited(quotes + hashes)
    }

    private fun identifier() {
        val start = i++
        while (source.getOrNull(i)?.let { it.isLetterOrDigit() || it == '_' } == true) i++
        if (i - start > 3) return
        val id = source.substring(start, i)
        when {
            language == "py" && id.lowercase() in pythonPrefixes && source.getOrNull(i) in listOf('"', '\'') ->
                quoted(raw = 'r' in id.lowercase())
            language == "rs" && id in setOf("r", "br", "cr") -> {
                val hashesStart = i
                while (source.getOrNull(i) == '#') i++
                if (source.getOrNull(i) != '"') {
                    i = hashesStart
                    return
                }
                val close = "\"" + source.substring(hashesStart, i)
                i++
                delimited(close)
            }
            (language == "cpp" || language == "h") && id in cppRawPrefixes && at("\"") -> {
                val startDelimiter = i + 1
                var endDelimiter = startDelimiter
                while (endDelimiter - startDelimiter <= 16) {
                    val ch = source.getOrNull(endDelimiter) ?: return
                    if (ch == '(') {
                        i = endDelimiter + 1
                        delimited(")" + source.substring(startDelimiter, endDelimiter) + "\"")
                        return
                    }
                    if (ch.isWhitespace() || ch in "\\)") return
                    endDelimiter++
                }
            }
        }
    }

    private fun quoted(raw: Boolean = false, collect: Boolean = true) {
        val quote = source[i]
        val charOnly = quote == '\'' && language != "lua" && language != "py"
        // Rust lifetimes ('a, 'static) are not character literals.
        if (charOnly && language == "rs") {
            var end = i + 1
            while (source.getOrNull(end)?.let { it.isLetterOrDigit() || it == '_' } == true) end++
            if (end > i + 1 && source.getOrNull(end) != '\'') {
                i = end
                return
            }
        }
        val triple = language in setOf("py", "java", "kt", "swift") && at(quote.toString().repeat(3))
        val delimiter = if (triple) quote.toString().repeat(3) else quote.toString()
        i += delimiter.length
        if (triple && language == "kt") {
            delimited(delimiter)
            return
        }
        val value = StringBuilder()
        val multiline = triple || language == "rs"
        while (i < source.length) {
            if (at(delimiter)) {
                i += delimiter.length
                if (collect && !charOnly) emit(value.toString())
                return
            }
            if (!multiline && source[i] == '\n') return
            val ch = source[i++]
            if (ch == '\\' && i < source.length) {
                if (raw) {
                    value.append(ch).append(source[i++])
                } else {
                    appendEscape(value)
                }
            } else {
                value.append(ch)
            }
        }
    }

    private fun appendEscape(target: StringBuilder) {
        when (val ch = source[i++]) {
            'n', 'r' -> target.append('\n')
            't' -> target.append('\t')
            '\n' -> if (language == "rs") {
                while (source.getOrNull(i)?.isWhitespace() == true) i++
            }
            '\\', '\'', '"' -> target.append(ch)
            'x', 'u', 'U' -> {
                val braces = ch == 'u' && language in setOf("rs", "swift", "lua") && source.getOrNull(i) == '{'
                val start = if (braces) i + 1 else i
                var end = start
                val limit = if (braces || (ch == 'x' && cFamily)) 8 else if (ch == 'x') 2 else if (ch == 'u') 4 else 8
                while (end - start < limit && source.getOrNull(end)?.digitToIntOrNull(16) != null) end++
                val complete = if (braces) source.getOrNull(end) == '}' else (end - start == limit || ch == 'x' && cFamily)
                val code = source.substring(start, end).toIntOrNull(16)
                if (complete && code != null && Character.isValidCodePoint(code)) {
                    target.appendCodePoint(code)
                    i = end + if (braces) 1 else 0
                } else {
                    target.append('\\').append(ch)
                }
            }
            else -> target.append('\\').append(ch)
        }
    }
}

private val pythonPrefixes = setOf("r", "u", "b", "f", "br", "rb", "fr", "rf", "t", "tr", "rt")
private val cppRawPrefixes = setOf("R", "u8R", "uR", "UR", "LR")
private val encodingDeclaration = Regex("""coding[:=]\s*[-\w.]+""")
