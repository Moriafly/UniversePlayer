package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObscureKaraokeLyricsTest {
    @Test fun bilibiliCuesUseSecondsAndKeepCaptionBreaks() {
        val result = decodeBccLyrics(
            """{"font_size":0.4,"body":[{"from":1.25,"to":2.001,"location":2,"content":"Hello & 您好\n&lt;" }]}""",
        )!!
        assertTrue(result.contains("""begin="1250ms" end="2001ms">Hello &amp; 您好<br/>&amp;lt;"""))
        assertNull(decodeBccLyrics("""{"body":[{"from":2,"to":1,"content":"Not lyrics"}]}"""))
        assertNull(decodeBccLyrics("""{"body":[{"from":"2","to":3,"content":"Not native seconds"}]}"""))
        assertNull(decodeBccLyrics("""{"body":[{"content":"Not timed BCC"}]}"""))
        assertNull(decodeBccLyrics("""{"unknown":""" + "[".repeat(80) + "]".repeat(80) + "}"))
    }

    @Test fun kaiKeepsRelativeWordStartsAndEndsAndSkipsDisabledLines() {
        val descriptor = """
            {"kai_version":"1.0","timing":{"reference":"aligned_to_vocals_wav","offset_sec":0.125},"lines":[
                {"start":1,"end":2.5,"text":"Hello world","word_timing":[[0,0.3],[0.4,1.5]]},
                {"start":3,"end":4,"text":"disabled","disabled":true},
                {"start":5,"end":6,"text":"invalid alignment","word_timing":[[0,1]]}
            ]}
        """.trimIndent()
        val file = File.createTempFile("karaoke", ".kai")
        try {
            fun pack(name: String, text: String) = ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry(name)); it.write(text.toByteArray()); it.closeEntry()
                it.putNextEntry(ZipEntry("vocals.mp3")); it.write(byteArrayOf(0)); it.closeEntry()
            }
            pack("song.json", descriptor)
            val result = readKaiKaraokeLyrics(file)!!
            assertTrue(result.contains("""begin="1125ms" end="2625ms"""))
            assertTrue(result.contains("""<span begin="1125ms" end="1425ms">Hello</span> <span begin="1525ms" end="2625ms">world</span>"""))
            assertTrue(result.contains("""begin="5125ms" end="6125ms">invalid alignment</p>"""))
            assertTrue("disabled" !in result)
            pack("nested/song.json", descriptor)
            assertNull(readKaiKaraokeLyrics(file))
            pack("song.json", descriptor.replace("1.0", "2.0"))
            assertNull(readKaiKaraokeLyrics(file))
        } finally {
            file.delete()
        }
    }

    @Test fun qtProjectUsesOnlyExplicitLyricSlotAndKeepsTimingMarkers() {
        fun project(vararg fields: Pair<Int, String>): ByteArray = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use {
                it.writeInt(fields.size)
                fields.forEach { (id, value) ->
                    val text = value.toByteArray(Charsets.UTF_16BE)
                    it.writeInt(id); it.writeInt(text.size); it.write(text)
                }
            }
        }.toByteArray()
        val guten = project(
            8 to "[00:01.23]风 [00:01.500]起[00:02.000]{beach.png}\n# comment",
            2 to "../../../does-not-exist.mp3",
            0 to "BONIFACI",
        )
        val native = decodeKleProjectLyrics(guten)!!
        assertTrue(native.contains("""begin="1230ms" end="2000ms"""))
        assertTrue(native.contains(""">风 </span><span begin="1500ms" end="2000ms">起"""))
        assertTrue("comment" !in native && "beach.png" !in native && "does-not-exist" !in native)
        assertNull(decodeKleProjectLyrics(guten.copyOf(guten.size - 1)))
        assertNull(decodeKleProjectLyrics(project(8 to "[00:01.23]text", 0 to "NOPE")))
        val legacy = decodeKleProjectLyrics(project(3 to "<1234|ignored>海 &amp; sky<2345>", 0 to "BONIFACI"))!!
        assertTrue(legacy.contains("""begin="1234ms" end="2345ms">海 &amp; sky"""))
        assertNotNull(decodeKleProjectLyrics(project(8 to "# draft\nuntimed text", 0 to "BONIFACI")))
    }
}
