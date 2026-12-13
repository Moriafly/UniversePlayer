package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchiveKaraokeLyricsTest {
    @Test fun midiTracksApplyTempoChanges() {
        val tempos = byteArrayOf(0, -1, 0x51, 3, 0x07, -95, 0x20, -125, 0x60, -1, 0x51, 3, 0x0f, 0x42, 0x40)
        val lyricTrack = event(0, 1, "@KMIDI KARAOKE FILE") +
            event(0, 1, "/Hel") + event(1, 1, "lo") +
            event(0x83, 0x5f, 1, "/again") + event(0x83, 0x60, 1, "/Last line")
        val bytes = ByteArrayOutputStream().also { raw ->
            DataOutputStream(raw).use { out ->
                out.writeBytes("MThd")
                out.writeInt(6)
                out.writeShort(1)
                out.writeShort(2)
                out.writeShort(480)
                for (track in listOf(tempos, lyricTrack)) {
                    out.writeBytes("MTrk")
                    out.writeInt(track.size + 4)
                    out.write(track)
                    out.write(byteArrayOf(0, -1, 47, 0))
                }
            }
        }.toByteArray()
        assertEquals("[00:00.000]Hello\n[00:00.500]again\n[00:01.500]Last line\n", decodeMidiKaraoke(bytes))
        assertNull(decodeMidiKaraoke(bytes.copyOf(bytes.size - 1)))
    }

    @Test fun kokUsesDecimalSecondsWithoutPrintingTimeTokens() {
        assertEquals("[00:07.905]First word\n[00:11.100]Next line\n",
            decodeDelKokLyrics("First ;7,9050634;word;8,0651993;\r\nNext line;11.10;"))
        assertNull(decodeDelKokLyrics("word;last"))
        assertNull(decodeDelKokLyrics("word;4;more;3"))
    }

    @Test fun karyLoadsOnlyProjectLyrics() {
        val project = "lyrics \"\"\"\n[Verse 1]\nHello world\nAgain\n\"\"\"\n\ntimings {\n    line 2 0.512 (e)5.0 + 0.0 0.5\n    line 3 10.25\n}\n"
        assertEquals("[00:00.512]Hello world\n[00:10.250]Again\n", decodeKaryLyrics(archive(project)))
        assertNull(decodeKaryLyrics(archive("meta {\n    title \"Hello\"\n}\n")))
    }

    @Test fun wrdDoesNotPretendTheSidecarSuppliesAClock() {
        val src = "@STARTUP(427)\r\n@WAIT(1,0)\r\n雨が;\r\n降る\r\n@WMODE(24,1)\r\n|静か|_に\r\n@END\r\nnot part of song"
        assertEquals("雨が降る\n静かに", decodeWrdLyrics(src.toByteArray(java.nio.charset.Charset.forName("Shift_JIS"))))
        assertNull(decodeWrdLyrics("an ordinary text file".encodeToByteArray()))
    }


    private fun event(delta: Int, kind: Int, text: String): ByteArray =
        event(delta, -1, kind, text)
    private fun event(first: Int, second: Int, kind: Int, text: String): ByteArray =
        (if (second < 0) byteArrayOf(first.toByte()) else byteArrayOf(first.toByte(), second.toByte())) +
            byteArrayOf(-1, kind.toByte(), text.length.toByte()) + text.encodeToByteArray()

    private fun archive(value: String): ByteArray = ByteArrayOutputStream().also { raw ->
        ZipOutputStream(raw).use { stream ->
            stream.putNextEntry(ZipEntry("project.kdl"))
            stream.write(value.encodeToByteArray())
            stream.closeEntry()
            stream.putNextEntry(ZipEntry("song.mp3"))
            stream.write(byteArrayOf(1, 2, 3))
            stream.closeEntry()
        }
    }.toByteArray()
}
