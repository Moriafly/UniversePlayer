package com.moriafly.universeplayer.lyrics

import java.io.File
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Test

class HarLyricBodiesTest {
    @Test fun extractsOnlyResponseContentAndIgnoresOtherResponses() {
        val lrc = "[00:01.25]First line"
        val ignored = """{"request":{"url":"https://example.invalid/[00:02]request","content":{"text":"[00:02]SECRET"}},"response":{"headers":[{"name":"lyric","value":"[00:02]SECRET"}],"content":{"text":"{\"text\":\"no arbitrary transcript\",\"token\":\"private\"}"}}}"""
        val encoded = Base64.getEncoder().encodeToString(lrc.toByteArray())
        val entry = """{"response":{"status":200,"content":{"encoding":"base64","text":"$encoded","mimeType":"application/octet-stream"}}}"""
        assertEquals(listOf(lrc), importFixture(fixture(ignored, entry, entry)))
    }

    @Test fun extractsStructuredLyricsWithoutMixingIndependentSongs() {
        val json = """{"lyrics":{"syncType":"LINE_SYNCED","lines":[{"startTimeMs":"1250","words":"第一句"},{"startTimeMs":62003,"words":"Next line"}]},"token":"secret"}"""
        assertEquals(
            listOf("[0:01.250]第一句\n[1:02.003]Next line", "Plain verse"),
            importFixture(fixture(entry(json), entry("""{"data":{"plainLyrics":"Plain verse","text":"Not lyrics"}}"""))),
        )
    }

    @Test fun refusesMalformedAndOutOfScopeBodies() {
        val valid = entry("[00:00.000]Line")
        assertEquals(emptyList<String>(), importFixture(fixture(valid).dropLast(1)))
        assertEquals(emptyList<String>(), importFixture(fixture(entry("B".repeat(524_289)))))
        assertEquals(emptyList<String>(), importFixture(fixture(entry("not lyrics"), entry("""{"text":"hello"}"""))))
        val tooDeep = "[".repeat(80) + "0" + "]".repeat(80)
        assertEquals(emptyList<String>(), importFixture(fixture("""{"unrelated":$tooDeep}""")))
    }

    @Test fun rejectsFailedHtmlAndUnsafeXmlResponses() {
        val error = entry("[00:00]Error").replace("200", "404")
        val html = entry("<html>\n[00:00]In footer</html>")
        val htmlMime = entry("[00:00]In footer").replace("\"content\":{", "\"content\":{\"mimeType\":\"text/html\",")
        val xml = entry("""<!DOCTYPE tt [<!ENTITY unrelated SYSTEM "file:///ignored">]><tt><p begin="1s">line</p></tt>""")
        assertEquals(emptyList<String>(), importFixture(fixture(error, html, htmlMime, xml)))
    }

    private fun fixture(vararg entries: String) =
        """{"log":{"version":"1.2","creator":{"name":"Test","version":"1"},"entries":[${entries.joinToString(",")}]}}"""

    private fun entry(body: String): String {
        val escaped = body.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        return """{"response":{"status":200,"content":{"text":"$escaped"}}}"""
    }

    private fun importFixture(text: String): List<String> {
        val file = File.createTempFile("lyrics", ".har")
        return try { file.writeText(text); readHarLyricBodies(file) } finally { file.delete() }
    }
}
