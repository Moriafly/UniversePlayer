package com.moriafly.universeplayer.lyrics

private const val TEXT_NOTATION_ROWS = 50_000
private const val TEXT_NOTATION_TOKENS = 150_000
private const val TEXT_NOTATION_STREAMS = 1024

internal fun readNotationText(text: String, extension: String): String? = when (extension) {
    "abc" -> decodeAbcLyrics(text)
    "ly", "ily" -> decodeLilyPondLyrics(text)
    "hum", "krn", "kern" -> decodeHumdrumLyrics(text)
    else -> null
}

private fun abcVisibleLine(value: String): String {
    val out = StringBuilder()
    var at = 0
    var afterHyphen = false
    val text = value.trim().replace(Regex("""^[0-9]{1,3}\.?\s+"""), "")
    while (at < text.length) {
        when (val c = text[at++]) {
            '%' -> break
            '\\' -> {
                val next = text.getOrNull(at)
                if (next in listOf('-', '_', '*', '|', '~', '%', '\\')) { out.append(next); at++ }
                else if (next != null) out.append(c)
                afterHyphen = false
            }
            '-' -> afterHyphen = true
            '*' , '_', '|' -> Unit
            '~' -> { out.append(' '); afterHyphen = false }
            ' ', '\t' -> if (!afterHyphen && out.isNotEmpty() && out.last() != ' ') out.append(' ')
            else -> { out.append(c); afterHyphen = false }
        }
    }
    return out.toString().trim()
}

private val abcHeader = Regex("""^([A-Za-z+]):(.*)$""")
private fun decodeAbcLyrics(source: String): String? {
    val output = mutableListOf<NotationWords>()
    val voices = linkedMapOf<String, MutableList<NotationWords>>()
    val full = mutableListOf<String>()
    var header = false
    var body = false
    var voice = ""
    var stanza = 0
    var pending: Pair<Char, String>? = null
    fun appendLine(kind: Char, value: String) {
        val text = if (kind == 'w') abcVisibleLine(value) else value.trim()
        if (text.isEmpty()) return
        if (kind == 'W') full += text else {
            require(stanza < TEXT_NOTATION_STREAMS)
            val channel = voices.getOrPut(voice) { mutableListOf() }
            require(voices.size <= TEXT_NOTATION_STREAMS)
            while (channel.size <= stanza) channel += NotationWords()
            channel[stanza++].also { it.add(text); it.breakLine() }
        }
    }
    fun finish() {
        pending?.let { (kind, text) -> appendLine(kind, text) }
        pending = null
        if (header && body) {
            if (voices.values.any { list -> list.any { it.result().isNotEmpty() } }) {
                output.addAll(voices.values.flatten())
            } else if (full.isNotEmpty()) {
                output += NotationWords().also { word -> full.forEach { word.add(it); word.breakLine() } }
            }
        }
        require(output.size <= TEXT_NOTATION_STREAMS)
        full.clear()
        voices.clear()
        voice = ""
        stanza = 0
        body = false
    }
    for ((i, original) in source.lineSequence().withIndex()) {
        require(i < TEXT_NOTATION_ROWS)
        val line = original.trim()
        if (line.isEmpty() || line.startsWith('%')) continue
        val match = abcHeader.matchEntire(line)
        val key = match?.groupValues?.get(1)?.single()
        val value = match?.groupValues?.get(2).orEmpty()
        if (key == '+' && pending != null) {
            val prior = requireNotNull(pending)
            pending = prior.first to (prior.second.removeSuffix("\\") + " " + value)
            require(requireNotNull(pending).second.length <= 65536)
            continue
        }
        pending?.let { (kind, content) ->
            if (content.endsWith('\\') && key == null) {
                pending = kind to (content.dropLast(1) + " " + line)
                require(requireNotNull(pending).second.length <= 65536)
                return@let
            }
            appendLine(kind, content)
            pending = null
        }
        if (pending != null) continue
        when (key) {
            'X' -> { finish(); header = value.trim().toIntOrNull() != null }
            'K' -> if (header && value.isNotBlank()) body = true
            'V' -> { voice = value.trim().takeWhile { !it.isWhitespace() }; stanza = 0 }
            'W', 'w' -> if (body) {
                require(value.length <= 65536)
                pending = key to value
            }
            null -> if (body) {
                val voiceOverride = Regex("""^\[V:([^]]+)\]""").find(line)
                voiceOverride?.groupValues?.get(1)?.let { voice = it }
                stanza = 0
            }
            else -> Unit
        }
    }
    finish()
    return assembleNotationWords(output)
}

private enum class LilyClass { WORD, COMMAND, QUOTED, OPEN, CLOSE, CONTROL }
private data class LilyItem(val type: LilyClass, val text: String)

private fun lilyTokens(source: String): List<LilyItem> {
    val out = mutableListOf<LilyItem>()
    var i = 0
    fun quoted(): String {
        val result = StringBuilder()
        i++
        while (i < source.length) {
            val ch = source[i++]
            if (ch == '"') return result.toString()
            if (ch == '\\') {
                val next = source.getOrNull(i++) ?: error("unfinished LilyPond escape")
                result.append(if (next == 'n' || next == 't') ' ' else next)
            } else result.append(ch)
        }
        error("unfinished LilyPond string")
    }
    fun skipOpaque() {
        // Scheme and embedded Lily music inside Scheme are never entered as lyric syntax.
        if (source.startsWith("#{", i)) {
            val end = source.indexOf("#}", i + 2)
            require(end >= 0)
            i = end + 2
        } else {
            i++
            if (source.getOrNull(i) == '\'') i++
            if (source.getOrNull(i) != '(') {
                if (source.getOrNull(i) == '"') quoted()
                else while (i < source.length && !source[i].isWhitespace() && source[i] !in "{}") i++
            } else {
                var depth = 0
                while (i < source.length) {
                    when (source[i]) {
                        '(' -> { require(++depth <= 64); i++ }
                        ')' -> { i++; if (--depth == 0) return }
                        '"' -> quoted()
                        ';' -> i = source.indexOf('\n', i).takeIf { it >= 0 } ?: source.length
                        else -> i++
                    }
                }
            }
        }
    }
    while (i < source.length) {
        require(out.size < TEXT_NOTATION_TOKENS)
        val c = source[i]
        when {
            c.isWhitespace() -> i++
            source.startsWith("%{", i) -> {
                val end = source.indexOf("%}", i + 2)
                require(end >= 0)
                i = end + 2
            }
            c == '%' -> i = source.indexOf('\n', i).takeIf { it >= 0 } ?: source.length
            c == '#' || c == '$' -> { skipOpaque(); out += LilyItem(LilyClass.CONTROL, "#") }
            c == '"' -> out += LilyItem(LilyClass.QUOTED, quoted())
            c == '{' -> { out += LilyItem(LilyClass.OPEN, "{"); i++ }
            c == '}' -> { out += LilyItem(LilyClass.CLOSE, "}"); i++ }
            c == '\\' -> {
                val start = ++i
                while (i < source.length && (source[i].isLetter() || source[i] == '-')) i++
                if (start == i && i < source.length) i++
                out += LilyItem(LilyClass.COMMAND, source.substring(start, i))
            }
            else -> {
                val start = i++
                while (i < source.length && !source[i].isWhitespace() && source[i] !in "\\#%{}\"$") i++
                out += LilyItem(LilyClass.WORD, source.substring(start, i))
            }
        }
    }
    return out
}

private fun decodeLilyPondLyrics(source: String): String? {
    val tokens = lilyTokens(source)
    fun ending(begin: Int): Int {
        var depth = 0
        for (i in begin until tokens.size) {
            if (tokens[i].type == LilyClass.OPEN) require(++depth <= 64)
            if (tokens[i].type == LilyClass.CLOSE && --depth == 0) return i
        }
        error("unclosed LilyPond lyrics")
    }
    val streams = mutableListOf<NotationWords>()
    var cursor = 0
    val lyricsCommands = setOf("lyricmode", "addlyrics", "lyricsto", "lyrics")
    val settingCommands = setOf("set", "unset", "override", "revert", "once", "markup", "markuplist", "include", "repeat", "skip", "tweak", "tweakTemp")
    while (cursor < tokens.size) {
        val token = tokens[cursor++]
        if (token.type != LilyClass.COMMAND || token.text !in lyricsCommands) {
            continue
        }
        if (token.text == "lyricsto" && tokens.getOrNull(cursor)?.type in setOf(LilyClass.QUOTED, LilyClass.WORD)) cursor++
        if (tokens.getOrNull(cursor)?.type != LilyClass.OPEN) continue
        val stop = ending(cursor)
        val buf = mutableListOf<Pair<String, Boolean>>()
        cursor++
        while (cursor < stop) {
            val item = tokens[cursor++]
            if (item.type == LilyClass.COMMAND && item.text in settingCommands) {
                when (item.text) {
                    "set", "override" -> {
                        if (cursor < stop && tokens[cursor].type == LilyClass.WORD) cursor++
                        if (cursor < stop && tokens[cursor].text == "=") {
                            cursor++
                            if (cursor < stop && tokens[cursor].type != LilyClass.OPEN) cursor++
                        }
                    }
                    "tweak", "tweakTemp" -> {
                        if (cursor < stop && tokens[cursor].type == LilyClass.WORD) cursor++
                        if (cursor < stop && tokens[cursor].type in setOf(LilyClass.CONTROL, LilyClass.QUOTED, LilyClass.WORD, LilyClass.COMMAND)) cursor++
                    }
                    "unset", "revert", "skip", "include" -> if (cursor < stop && tokens[cursor].type in setOf(LilyClass.WORD, LilyClass.QUOTED)) cursor++
                    "markup", "markuplist", "repeat" -> {
                        if (item.text == "repeat") repeat(2) { if (cursor < stop && tokens[cursor].type == LilyClass.WORD) cursor++ }
                        if (cursor < stop && tokens[cursor].type == LilyClass.OPEN) cursor = ending(cursor) + 1
                        else if (cursor < stop && tokens[cursor].type == LilyClass.QUOTED) cursor++
                    }
                }
                continue
            }
            if (item.type == LilyClass.OPEN) { cursor = ending(cursor - 1) + 1; continue }
            if (item.type == LilyClass.QUOTED || item.type == LilyClass.WORD) {
                if (item.type == LilyClass.WORD && item.text == "--") {
                    if (buf.isNotEmpty()) buf[buf.lastIndex] = buf.last().first to true
                    continue
                }
                if (item.type == LilyClass.WORD && item.text.firstOrNull()?.isLetter() != true) continue
                val text = if (item.type == LilyClass.WORD) item.text.replace(Regex("[0-9]+\\.*$"), "").replace('~', ' ') else item.text
                if (text.isNotBlank()) buf += text to false
            }
        }
        if (buf.isNotEmpty()) {
            require(streams.size < TEXT_NOTATION_STREAMS)
            streams += NotationWords().also { word -> buf.forEach { (text, join) -> word.add(text, join) } }
        }
        cursor = stop + 1
    }
    return assembleNotationWords(streams)
}

private data class HumTrack(val type: String, val lyric: NotationWords?)
private fun decodeHumdrumLyrics(source: String): String? {
    val streams = mutableListOf<NotationWords>()
    var tracks = mutableListOf<HumTrack>()
    var header = false
    var terminated = false
    fun track(type: String): HumTrack {
        val lyric = if (type in setOf("**text", "**silbe")) NotationWords().also {
            require(streams.size < TEXT_NOTATION_STREAMS)
            streams.add(it)
        } else null
        return HumTrack(type, lyric)
    }
    for ((i, raw) in source.lineSequence().withIndex()) {
        require(i < TEXT_NOTATION_ROWS)
        if (raw.isBlank() || raw.startsWith("!!")) continue
        val values = raw.trimEnd('\r').split('\t')
        require(values.size <= TEXT_NOTATION_STREAMS)
        if (tracks.isEmpty()) {
            if (!values.all { it.startsWith("**") }) return null
            header = true
            terminated = false
            tracks = values.map(::track).toMutableList()
            continue
        }
        if (values.size != tracks.size) return null
        if (values.first().startsWith("!")) continue
        if (values.first().startsWith("*")) {
            val next = mutableListOf<HumTrack>()
            var col = 0
            while (col < tracks.size) {
                val original = tracks[col]
                val directive = values[col]
                when (directive) {
                    "*-" -> Unit
                    "*^" -> { next += original; next += track(original.type) }
                    "*+" -> { next += original; next += track("") }
                    "*v" -> {
                        val start = col
                        while (col + 1 < tracks.size && values[col + 1] == "*v") col++
                        if (col == start) return null
                        next += original
                    }
                    "*x" -> {
                        val other = (col + 1 until tracks.size).firstOrNull { values[it] == "*x" } ?: return null
                        next += tracks[other]
                        for (copy in col + 1 until other) {
                            if (values[copy] != "*") return null
                            next += tracks[copy]
                        }
                        next += original
                        col = other
                    }
                    else -> next += if (directive.startsWith("**") && directive != original.type) track(directive) else original
                }
                col++
            }
            tracks = next
            if (tracks.isEmpty()) terminated = true
            continue
        }
        if (values.first().startsWith("=")) continue
        for (col in values.indices) {
            val lyric = tracks[col].lyric ?: continue
            val value = values[col]
            if (value in setOf(".", "|", "%") || value.isBlank() || value.startsWith('=') || value.startsWith('!')) continue
            for (token in value.split(' ').filter(String::isNotBlank)) {
                val connect = token.endsWith('-') || token.endsWith('~')
                val display = token.trim('-').trimStart('~').replace('~', '-')
                lyric.add(display, connect, display.firstOrNull() in setOf('.', ',', '!', '?', ';', ':'))
            }
        }
    }
    if (!header || !terminated) return null
    return assembleNotationWords(streams)
}
