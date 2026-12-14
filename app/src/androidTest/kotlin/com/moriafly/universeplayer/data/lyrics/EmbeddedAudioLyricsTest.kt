package com.moriafly.universeplayer.data.lyrics

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.library.MAX_LOCAL_TEXT_BYTES
import java.io.File
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmbeddedAudioLyricsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun readsTagsThroughTheDocumentImporterWithoutChangingTheFile() {
        for ((extension, data) in fixtures) {
            val bytes = Base64.getDecoder().decode(data)
            withFile(extension, bytes) { file ->
                assertEquals(extension, "An authored lyric", readImportedLyrics(context, Uri.fromFile(file)))
                assertArrayEquals(bytes, file.readBytes())
            }
        }
    }

    @Test fun audioWithoutLyricsDoesNotFallThroughToText() {
        val audio = Base64.getDecoder().decode(fixtures.getValue("MP3"))
        // Strip the whole ID3v2 tag, leaving only MPEG frames.
        val size = (6..9).fold(0) { value, i -> (value shl 7) or audio[i].toInt() }
        withFile("mp3", audio.copyOfRange(10 + size, audio.size)) {
            assertNull(readImportedLyrics(context, Uri.fromFile(it)))
        }
    }

    @Test fun ordinaryLrcStillImportsAsText() {
        val source = "[00:01.20]一行歌词"
        withFile("lrc", source.encodeToByteArray()) {
            assertEquals(source, readImportedLyrics(context, Uri.fromFile(it)))
        }
    }

    @Test fun prefersTimedTagsAndRejectsInvalidCandidates() {
        val timed = "[00:12.345]Hello"
        val tags = mapOf(
            "LYRICS" to arrayOf("Hello"),
            "SYNCEDLYRICS" to arrayOf("  ", "invalid\u0000", "\uFEFF$timed"),
        )
        assertEquals(timed, embeddedLyrics(tags))
        assertEquals("Verse", embeddedLyrics(mapOf("LYRICS:eng" to arrayOf("Verse"))))
        assertNull(embeddedLyrics(mapOf("TITLE" to arrayOf("Not lyrics"))))
        assertNull(embeddedLyrics(mapOf("LYRICS" to arrayOf("词".repeat(MAX_LOCAL_TEXT_BYTES / 3 + 1)))))
    }

    private fun withFile(extension: String, bytes: ByteArray, check: (File) -> Unit) {
        val file = File.createTempFile("embedded-", ".$extension", context.cacheDir)
        try {
            file.writeBytes(bytes)
            check(file)
        } finally {
            file.delete()
        }
    }

    // Short silence generated with FFmpeg anullsrc. MP3 has an ID3 USLT frame;
    // FLAC and Opus use Vorbis comments, M4A uses the ©lyr atom.
    private val fixtures = mapOf(
        "MP3" to
            "SUQzBAAAAAAAIVVTTFQAAAAXAAADZW5nAEFuIGF1dGhvcmVkIGx5cmljAP/7UMQAA8AAAaQAAAAgAAA0gAAABExBTUUzLjEw" +
                "MFVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVMQU1FMy4xMDBVVVVVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVX/+1LEXYPAAAGkAAAAIAAANIAAAARVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVf/7UsShg8AAAaQAAAAgAAA0gAAABFVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV" +
                "VVVVVVVVVVVVVVVVVVVVVVVVVVVV",
        "flac" to
            "ZkxhQwAAACISABIAAAANAAANCsRA8AAACJ1Rbz+oPZd9RMBQ4p5aHzQQhAAASAwAAABMYXZmNjEuNy4xMDMCAAAAGAAAAGx5" +
                "cmljcz1BbiBhdXRob3JlZCBseXJpYxQAAABlbmNvZGVyPUxhdmY2MS43LjEwM//4eQgACJwUAAAALrc=",
        "opus" to
            "T2dnUwACAAAAAAAAAABLDDZSAAAAAGYNy5EBE09wdXNIZWFkAQE4AYC7AAAAAABPZ2dTAAAAAAAAAAAAAEsMNlIBAAAADI6X" +
                "HQFZT3B1c1RhZ3MMAAAATGF2ZjYxLjcuMTAzAgAAAB0AAABlbmNvZGVyPUxhdmM2MS4xOS4xMDEgbGlib3B1cxgAAABseXJp" +
                "Y3M9QW4gYXV0aG9yZWQgbHlyaWNPZ2dTAASYCgAAAAAAAEsMNlICAAAAF8F8+AMDAwP4//74//74//4=",
        "m4a" to
            "AAAAHGZ0eXBNNEEgAAACAE00QSBpc29taXNvMgAAAAhmcmVlAAAAKW1kYXTeAgBMYXZjNjEuMTkuMTAxAAIwQA4BGCAHARgg" +
                "BwEYIAcAAAMzbW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAAADIAAQAAAQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAA" +
                "AAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAjV0cmFrAAAAXHRraGQAAAADAAAA" +
                "AAAAAAAAAAABAAAAAAAAADIAAAAAAAAAAAAAAAEBAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAA" +
                "AAAAAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAAAyAAAEAAABAAAAAAGtbWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAACs" +
                "RAAADJ1VxAAAAAAALWhkbHIAAAAAAAAAAHNvdW4AAAAAAAAAAAAAAABTb3VuZEhhbmRsZXIAAAABWG1pbmYAAAAQc21oZAAA" +
                "AAAAAAAAAAAAJGRpbmYAAAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAAABHHN0YmwAAABqc3RzZAAAAAAAAAABAAAAWm1w" +
                "NGEAAAAAAAAAAQAAAAAAAAAAAAEAEAAAAACsRAAAAAAANmVzZHMAAAAAA4CAgCUAAQAEgICAF0AVAAAAAAENiAAADhUFgICA" +
                "BRIIVuUABoCAgAECAAAAIHN0dHMAAAAAAAAAAgAAAAMAAAQAAAAAAQAAAJ0AAAAcc3RzYwAAAAAAAAABAAAAAQAAAAQAAAAB" +
                "AAAAJHN0c3oAAAAAAAAAAAAAAAQAAAAVAAAABAAAAAQAAAAEAAAAFHN0Y28AAAAAAAAAAQAAACwAAAAac2dwZAEAAAByb2xs" +
                "AAAAAgAAAAH//wAAABxzYmdwAAAAAHJvbGwAAAABAAAABAAAAAEAAACKdWR0YQAAAIJtZXRhAAAAAAAAACFoZGxyAAAAAAAA" +
                "AABtZGlyYXBwbAAAAAAAAAAAAAAAAFVpbHN0AAAAJKl0b28AAAAcZGF0YQAAAAEAAAAATGF2ZjYxLjcuMTAzAAAAKalseXIA" +
                "AAAhZGF0YQAAAAEAAAAAQW4gYXV0aG9yZWQgbHlyaWM=",
    )
}
