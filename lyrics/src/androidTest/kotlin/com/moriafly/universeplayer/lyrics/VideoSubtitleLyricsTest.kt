package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoSubtitleLyricsTest {
    @Test fun importsNativeTextPacketKindsAndActualTimes() {
        val mov = "夜雨".toByteArray(Charsets.UTF_16)
        val tx3g = byteArrayOf(0, mov.size.toByte()) + mov + byteArrayOf(0, 0, 0, 8, 115, 116, 121, 108)
        val lines = decodeVideoLyricRecords(
            record(3, 2200, 525, tx3g) +
                record(2, 1000, 600, "0,0,Default,,0,0,0,,{\\i1}Quiet\\Nline".encodeToByteArray()) +
                record(4, 1850, 0, "<v Singer>Rain &amp; snow".encodeToByteArray()),
        )
        assertEquals(listOf("Quiet\nline", "Rain & snow", "夜雨"), lines.map(LyricLine::text))
        assertEquals(listOf(1000L, 1850L, 2200L), lines.map(LyricLine::timeMillis))
        assertEquals(listOf(1600L, null, 2725L), lines.map(LyricLine::endMillis))
        assertNull(decodeVideoLyricSource(record(1, 0, 0, "abc".encodeToByteArray()).copyOf(22)))
    }

    @Test fun usesOnlyExplicitLyricTagsAndSkipsId3TimingMetadata() {
        val lyric = "[00:01.20]The tide comes home"
        val frame = "\u0003eng\u0000$lyric".encodeToByteArray()
        val id3 = id3("USLT", frame)
        val privateTag = id3("PRIV", "com.apple.streaming.transportStreamTimestamp\u0000".encodeToByteArray())
        assertEquals(lyric, decodeVideoLyricSource(record(5, 0, 0, lyric.encodeToByteArray())))
        assertEquals(lyric, decodeVideoLyricSource(record(6, 0, 0, privateTag) + record(6, 0, 0, id3)))
        assertNull(decodeVideoLyricSource(record(6, 0, 0, privateTag)))
        assertNull(decodeVideoLyricSource(record(5, 5, 0, "not a tag".encodeToByteArray())))
    }

    private fun record(kind: Int, start: Long, duration: Long, payload: ByteArray) =
        ByteBuffer.allocate(21 + payload.size).put(kind.toByte()).putLong(start)
            .putLong(duration).putInt(payload.size).put(payload).array()

    private fun id3(frameId: String, payload: ByteArray): ByteArray {
        val frameSize = 10 + payload.size
        require(frameSize < 128)
        return ByteBuffer.allocate(10 + frameSize).put("ID3".encodeToByteArray()).put(3)
            .put(0).put(0).put(0).put(0).put(0).put(frameSize.toByte()).put(frameId.encodeToByteArray())
            .putInt(payload.size).putShort(0).put(payload).array()
    }
}
