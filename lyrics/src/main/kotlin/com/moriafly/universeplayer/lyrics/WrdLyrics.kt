package com.moriafly.universeplayer.lyrics

// MIMPI textual WRD language: https://github.com/albertz/timidity-macosx/blob/master/timidity/wrd_read.c
private val wrdStartup = Regex("(?i)^@STARTUP\\(\\d+\\)[ \\t]*;?$")
private val wrdMode = Regex("(?i)^@WMODE\\(\\s*\\d*\\s*,\\s*(\\d+)\\s*\\)")

/** Pull visible words from a textual MIMPI sidecar; no clock without the companion MIDI. */
fun decodeWrdLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 1..1024 * 1024) return null
    val text = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: java.nio.charset.CharacterCodingException) {
        try {
            java.nio.charset.Charset.forName("Shift_JIS").newDecoder()
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return null
        }
    }.removePrefix("\uFEFF").substringBefore('\u001a')
    if ('\u0000' in text) return null
    val lines = text.lineSequence().dropWhile { it.isBlank() }.iterator()
    if (!lines.hasNext() || !wrdStartup.matches(lines.next().trim())) return null
    var grouped = false
    val out = StringBuilder()
    while (lines.hasNext()) {
        val line = lines.next()
        if (line.startsWith('@') || line.startsWith('^')) {
            if (line.equals("@END", true) || line.startsWith("@END(", true)) break
            wrdMode.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { grouped = it != 0 }
            continue
        }
        val body = line.removeSuffix(";")
        if (grouped) {
            var literal = false
            var group = false
            for (char in body) {
                when {
                    literal -> { out.append(char); literal = false }
                    char == '\\' -> literal = true
                    char == '|' -> group = !group
                    char != '_' || group -> out.append(char)
                }
            }
        } else {
            out.append(body)
        }
        if (!line.endsWith(';')) out.append('\n')
    }
    return out.toString().trim().takeIf { it.isNotBlank() }
}
