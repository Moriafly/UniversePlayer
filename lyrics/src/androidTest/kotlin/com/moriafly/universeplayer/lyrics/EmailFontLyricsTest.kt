package com.moriafly.universeplayer.lyrics

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailFontLyricsTest {
    @Test fun importsOnlyExplicitLyricsFromAuthenticFonts() {
        // Self-authored minimal OpenType files and standard WOFF/Brotli conversions from fontTools.
        for ((extension, encoded) in fonts) {
            val bytes = Base64.getDecoder().decode(encoded)
            assertEquals(extension, "[00:01.20]Moon font fixture", decodeFontLyrics(bytes, extension))
            assertNull(extension, decodeFontLyrics(bytes.copyOf(11), extension))
        }
        val ttf = Base64.getDecoder().decode(fonts.getValue("ttf"))
        val original = "Lyrics:".toByteArray(Charsets.UTF_16BE)
        val replacement = "Notice:".toByteArray(Charsets.UTF_16BE)
        for (i in 0..ttf.size-original.size) {
            if (original.indices.all { j -> ttf[i+j] == original[j] }) replacement.copyInto(ttf,i)
        }
        val mac = "Lyrics:".toByteArray()
        val notice = "Notice:".toByteArray()
        for (i in 0..ttf.size-mac.size) {
            if (mac.indices.all { j -> ttf[i+j] == mac[j] }) notice.copyInto(ttf,i)
        }
        assertNull(decodeFontLyrics(ttf, "ttf"))
    }

    @Test fun mimeAndMboxDecodeNamedLyricAttachment() {
        val song = "[00:01.23]Moon mail fixture"
        val base64 = Base64.getEncoder().encodeToString(song.toByteArray())
        val message = """
            From: sender@example.invalid
            Subject: Review
            MIME-Version: 1.0
            Content-Type: multipart/mixed; boundary="inner"

            --inner
            Content-Type: text/plain; charset=utf-8

            Ordinary message goes here.
            --inner
            Content-Type: application/octet-stream
            Content-Disposition: attachment;
             filename*=UTF-8''Moon%20song.lrc
            Content-Transfer-Encoding: base64

            $base64
            --inner--
        """.trimIndent()
        assertEquals(song, decodeEmailLyrics(message.toByteArray(), "eml")?.trim())
        val header = "From sender@example.invalid Sun Dec 13 10:11:12 2026\n"
        val mbox = header + "Subject: Unrelated\n\nNothing to import.\n" + header + message
        assertEquals(song, decodeEmailLyrics(mbox.toByteArray(), "mbox")?.trim())
        assertNull(decodeEmailLyrics(message.substringBefore("--inner--").toByteArray(), "eml"))
        assertNull(decodeEmailLyrics(message.replace("Moon%20song.lrc", "notes.txt").toByteArray(), "eml"))
    }

    @Test fun importsVisibleMarkedBodiesNotArbitraryEmailText() {
        assertNull(decodeEmailLyrics("From: sender@example.invalid\nSubject: Meeting\n\nMeet at 10".toByteArray(), "eml"))
        val html = """
            Subject: Lyrics: Moon
            Content-Type: text/html; charset=UTF-8

            <div>First verse</div><div>Second verse &amp; chorus</div>
            <p hidden>Hidden lyric</p><div style='display : none !important'>Invisible</div>
            <script>Script comment</script><blockquote>Quoted reply</blockquote>
        """.trimIndent()
        val text = decodeEmailLyrics(html.toByteArray(), "eml")
        assertNotNull(text)
        assertTrue(text.orEmpty().contains("First verse\nSecond verse & chorus"))
        for (hidden in listOf("Hidden lyric", "Invisible", "Script comment", "Quoted reply"))
            assertFalse(text.orEmpty().contains(hidden))
        val qp = "Subject: Export\nContent-Type: text/plain; charset=UTF-8\nContent-Transfer-Encoding: quoted-printable\n\nLyrics: =E6=9C=88=\n=E4=BA=AE"
        assertEquals("月亮", decodeEmailLyrics(qp.toByteArray(), "eml"))
    }

    private val fonts = mapOf(
        "ttf" to "AAEAAAAKAIAAAwAgT1MvMkUAQ7AAAAEoAAAAYGNtYXAADABzAAABkAAAADRnbHlmAAAAAAAAAcwAAAABaGVhZC2fKIIAAACsAAAA" +
            "NmhoZWEDIgEuAAAA5AAAACRobXR4AfQAAAAAAYgAAAAGbG9jYQAAAAAAAAHEAAAABm1heHAAAwACAAABCAAAACBuYW1lj37J/AAA" +
            "AdAAAAG2cG9zdAAHAAAAAAOIAAAAJgABAAAAAQAAlwQq0l8PPPUAAwPoAAAAAOdEc9EAAAAA50Rz0QAAAAAAAAAAAAAAAwACAAAA" +
            "AAAAAAEAAAMg/zgAAAH0AAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAEAAAACAAAAAAAAAAAAAgAAAAAAAAAAAAAAAAAAAAAAAwH0" +
            "AZAABQAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAPz8/PwAAACAAIAMg/zgAAAMgAMgA" +
            "AAAAAAAAAAAAAAAAAAAgAAAB9AAAAAAAAAAAAAIAAAADAAAAFAADAAEAAAAUAAQAIAAAAAQABAABAAAAIP//AAAAIP///+EAAQAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAMAJYAAQAAAAAAAQAYAAAAAQAAAAAAAgAHABgAAQAAAAAAAwAeAB8AAQAAAAAABAAYAAAAAQAAAAAA" +
            "BgAeAB8AAQAAAAAACgAjAD0AAwABBAkAAQAwAGAAAwABBAkAAgAOAJAAAwABBAkAAwA8AJ4AAwABBAkABAAwAGAAAwABBAkABgA8" +
            "AJ4AAwABBAkACgBGANpMeXJpYyBQcm9qZWN0aW9uIEZpeHR1cmVSZWd1bGFyTHlyaWNQcm9qZWN0aW9uRml4dHVyZS1SZWd1bGFy" +
            "THlyaWNzOiBbMDA6MDEuMjBdTW9vbiBmb250IGZpeHR1cmUATAB5AHIAaQBjACAAUAByAG8AagBlAGMAdABpAG8AbgAgAEYAaQB4" +
            "AHQAdQByAGUAUgBlAGcAdQBsAGEAcgBMAHkAcgBpAGMAUAByAG8AagBlAGMAdABpAG8AbgBGAGkAeAB0AHUAcgBlAC0AUgBlAGcA" +
            "dQBsAGEAcgBMAHkAcgBpAGMAcwA6ACAAWwAwADAAOgAwADEALgAyADAAXQBNAG8AbwBuACAAZgBvAG4AdAAgAGYAaQB4AHQAdQBy" +
            "AGUAAAACAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIAAAADAAA=",
        "otf" to "T1RUTwAJAIAAAwAQQ0ZGIIwJB6EAAANsAAAAP09TLzJFAEOwAAABAAAAAGBjbWFwAAwAcwAAAxgAAAA0aGVhZC2fKIIAAACcAAAA" +
            "NmhoZWEDIgEuAAAA1AAAACRobXR4AfQAAAAAA6wAAAAGbWF4cAACUAAAAAD4AAAABm5hbWWPfsn8AAABYAAAAbZwb3N0AAMAAAAA" +
            "A0wAAAAgAAEAAAABAADAPrtgXw889QADA+gAAAAA50Rz0QAAAADnRHPRAAAAAAAAAAAAAAADAAIAAAAAAAAAAQAAAyD/OAAAAfQA" +
            "AAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAFAAAAIAAAADAfQBkAAFAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAEAAAAAAAAAAAAAAAA/Pz8/AAAAIAAgAyD/OAAAAyAAyAAAAAAAAAAAAAAAAAAAACAAAAAAAAwAlgABAAAAAAABABgAAAABAAAA" +
            "AAACAAcAGAABAAAAAAADAB4AHwABAAAAAAAEABgAAAABAAAAAAAGAB4AHwABAAAAAAAKACMAPQADAAEECQABADAAYAADAAEECQAC" +
            "AA4AkAADAAEECQADADwAngADAAEECQAEADAAYAADAAEECQAGADwAngADAAEECQAKAEYA2kx5cmljIFByb2plY3Rpb24gRml4dHVy" +
            "ZVJlZ3VsYXJMeXJpY1Byb2plY3Rpb25GaXh0dXJlLVJlZ3VsYXJMeXJpY3M6IFswMDowMS4yMF1Nb29uIGZvbnQgZml4dHVyZQBM" +
            "AHkAcgBpAGMAIABQAHIAbwBqAGUAYwB0AGkAbwBuACAARgBpAHgAdAB1AHIAZQBSAGUAZwB1AGwAYQByAEwAeQByAGkAYwBQAHIA" +
            "bwBqAGUAYwB0AGkAbwBuAEYAaQB4AHQAdQByAGUALQBSAGUAZwB1AGwAYQByAEwAeQByAGkAYwBzADoAIABbADAAMAA6ADAAMQAu" +
            "ADIAMABdAE0AbwBvAG4AIABmAG8AbgB0ACAAZgBpAHgAdAB1AHIAZQAAAAAAAgAAAAMAAAAUAAMAAQAAABQABAAgAAAABAAEAAEA" +
            "AAAg//8AAAAg////4QABAAAAAAADAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQAEAQABAQEfTHlyaWNQcm9qZWN0aW9u" +
            "Rml4dHVyZS1SZWd1bGFyAAEBAQiLD4vKEsIRAAAAAAACAQECAw4OAAH0AAAAAAAA",
        "woff" to "d09GRgABAAAAAALEAAoAAAAAA7AAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAABPUy8yAAABXAAAAC4AAABgRQBDsGNtYXAAAAGUAAAA" +
            "KQAAADQADABzZ2x5ZgAAAcgAAAABAAAAAQAAAABoZWFkAAAA9AAAADYAAAA2LZ8ogmhoZWEAAAEsAAAAGwAAACQDIgEuaG10eAAA" +
            "AYwAAAAGAAAABgH0AABsb2NhAAABwAAAAAYAAAAGAAAAAG1heHAAAAFIAAAAEwAAACAAAwACbmFtZQAAAcwAAADnAAABto9+yfxw" +
            "b3N0AAACtAAAAA8AAAAmAAcAAAABAAAAAQAAlwQq0l8PPPUAAwPoAAAAAOdEc9EAAAAA50Rz0QAAAAAAAAAAAAAAAwACAAAAAAAA" +
            "eJxjYGRgYFb4b8HAwPiFAQIYGVABIwBAwQJTAHicY2BkYGBgYoABBAsKAACXAAYAeJxjYGb8wjiBgZWBhYEwYETm2AMBkFJgUGBW" +
            "+G/BwMCswHACTb0CAwMA8fEFNQAAAfQAAAAAAAB4nGNgYGBiYGBgBmIRIMkIplkYFIA0CxCC+Ar//0PI/w/BfAYAT+IGfAAAAAAA" +
            "AAAAAAAAAAAAAHicdZDBagIxEIa/1cVSkZ57agM9K9HjYq97UhCvIihLVlZkAzEL+hY99dgH69N03A2YQhtI5pv/n5mEACM+Sbit" +
            "hOf2vK0eD5J13OeF18BpVDOI9CFvvEtlkj6KotkF7vHER+A+c74Cp1HNINKH5Hwvrq4q1MrZoyl8ZWuVVxffOLM2h+a0d619d4M5" +
            "jt1zpjZaZ3o6ment0sqI0tZelV0pC644KgoUKyHLESOZF81Si5oLXSRvxDWsZR+ET+wlv3f/1fu7c/xv75lM7tnIP2ghzZQJM4lb" +
            "ljKne0XZRt9SNPUH2fxOkAB4nGNgYsAPQPLMAAB9AAgA",
        "woff2" to "d09GMgABAAAAAAGMAAoAAAAAA7AAAAFEAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAABmAANAoBLAE2AiQDBgsGAAQgBYM2ByYbGwMA" +
            "HgVu0zMiIa3r0Uhunt6943neve6+JJ0btYVBjuXQdqkqvEfB8UX/i21ipfMZfYjWdqR5RcxbWcurqwuA/7vJ11igkyZGAfdC2fTL" +
            "KJCxvczbdpYGnFAC6TZxivYEUSjiEQUdfVHNKceepqkBel0kCJegQndHdIcvAchLe0HFFmJWxiVCyweXXUc+Kz8hFB6Nq/kjCO8M" +
            "9+UvjP9hrX/4vcw/3ABUBYTKxZywIWXxakEprVi4qW8iIM4QphUDZ1p1jh22uGHfhx+7YaKljcStAFoxd9SqJ59hw7CPi7G3//Wc" +
            "yvicOCv7DqzyWNYp/ZkqCilIIiORtmcNbEQNFUlF9xUyvEjTLPxt4npOZQyeU1+l8VL2HbDKY1mn9J3maxNOGeq1rNNEejZrgI2Q" +
            "BikkKuTe+kogm8NipcwzKEO0bwEA",
    )
}
