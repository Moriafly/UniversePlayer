package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

/** Finale MUSX explicit verse/chorus/section text. No private key, external references, or sync inference. */
internal fun decodeFinaleScoreLyrics(bytes: ByteArray): String? = runCatching {
    if (bytes.size !in 1..24 * 1024 * 1024) return null
    val compressed = scoreZipMember(bytes, setOf("score.dat")) ?: return null
    // The public format research in openmusx/denigma's ScoreFileEncoder documents this fixed
    // storage transform, based on Deguerre's research. It is not an authentication or license gate.
    val seed = 0x28006D45
    var state = seed
    for (offset in compressed.indices) {
        if (offset and 0x1FFFF == 0) state = seed
        state = state * 1103515245 + 12345
        val high = state ushr 16
        compressed[offset] = (compressed[offset].toInt() xor (high + high / 255)).toByte()
    }
    val xml = GZIPInputStream(ByteArrayInputStream(compressed)).use { stream ->
        val output = ByteArrayOutputStream()
        val block = ByteArray(8192)
        while (true) {
            val count = stream.read(block)
            if (count < 0) break
            require(output.size() + count <= 8 * 1024 * 1024)
            output.write(block, 0, count)
        }
        output.toByteArray()
    }
    val lyrics = linkedSetOf<String>()
    var size = 0
    readScoreXml(xml, "finale") { p, path ->
        if (path.size == 3 && path[1] == "texts" && path[2] in setOf("verse", "chorus", "section")) {
            val text = cleanFinaleScoreLyric(p.nextText())
            if (text.isNotBlank()) {
                size += text.length + 1
                require(size <= 524_288 && lyrics.size < 4096)
                lyrics += text
            }
            true
        } else false
    }
    lyrics.joinToString("\n").takeIf { it.isNotBlank() }
}.getOrNull()

private val finaleFontTags = Regex("""\^(?:font|fontid|fontmus|fonttxt|fontnum|size|nfx|efx|baseline|tracking|color)\([^()\r\n]{0,160}\)""", RegexOption.IGNORE_CASE)
private fun cleanFinaleScoreLyric(text: String): String = text.replace(finaleFontTags, "")
    .replace("^^", "^").replace('_', ' ').replace('\u00A0', ' ').trim()
