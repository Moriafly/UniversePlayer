package com.moriafly.universeplayer.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioLyricPcmTest {
    @Test fun bundledDecoderStreamsDistinctLocalContainersAt16kMono() = runBlocking {
        val instruments = InstrumentationRegistry.getInstrumentation()
        for (extension in listOf("wav", "flac", "mp3", "ogg", "opus", "m4a", "aac", "wma", "aiff", "ape")) {
            val temp = File.createTempFile("pcm-lyric-", ".$extension", instruments.targetContext.cacheDir)
            try {
                ZipInputStream(instruments.context.assets.open("audio-lyrics-fixtures.zip")).use { input ->
                    var entry = input.nextEntry
                    while (entry != null && entry.name != "tone.$extension") entry = input.nextEntry
                    checkNotNull(entry) { "Missing authored test fixture .$extension" }
                    temp.outputStream().use(input::copyTo)
                }
                var delivered = 0L
                var peak = 0f
                val result = decodeFloatAudioForLyrics(instruments.targetContext.contentResolver, Uri.fromFile(temp)) {
                    samples, count, start ->
                    assertEquals(delivered, start)
                    repeat(count) { index -> peak = maxOf(peak, kotlin.math.abs(samples[index])) }
                    delivered += count
                    true
                }
                assertEquals(extension, AudioLyricPcmStop.END_OF_INPUT, result.stop)
                assertEquals(delivered, result.samplesDecoded)
                if (extension == "ape") assertEquals(4800L, delivered)
                else assertTrue(extension, delivered in 6_000L..7_500L)
                assertTrue(extension, peak in 0.05f..0.5f)
            } finally {
                temp.delete()
            }
        }
    }

    @Test fun boundedBlocksExposeExactOffsetsAndSanitizeSamples() {
        var reads = 0
        var checks = 0
        val chunks = mutableListOf<FloatArray>()
        val offsets = mutableListOf<Long>()
        val result = readLyricPcm(sampleLimit = 6, read = { buffer ->
            reads++
            for (sample in floatArrayOf(Float.NaN, -2f, .5f, 2f)) buffer.putFloat(sample)
            16
        }, onPcm = { samples, count, offset ->
            chunks.add(samples.copyOf(count))
            offsets.add(offset)
            true
        }, checkCancellation = { checks++ })
        assertEquals(AudioLyricPcmResult(6, AudioLyricPcmStop.DURATION_LIMIT), result)
        assertEquals(listOf(0L, 4L), offsets)
        assertEquals(2, reads)
        assertEquals(4, checks)
        assertArrayEquals(floatArrayOf(0f, -1f, .5f, 1f), chunks[0], 0f)
        assertArrayEquals(floatArrayOf(0f, -1f), chunks[1], 0f)
    }

    @Test fun callerCanStopAndMalformedBlocksAreRejected() {
        val result = readLyricPcm(2, { buffer -> buffer.putFloat(.1f); 4 }, { _, count, offset ->
            assertEquals(1, count)
            assertEquals(0L, offset)
            false
        }, {})
        assertEquals(AudioLyricPcmResult(1, AudioLyricPcmStop.CONSUMER_STOPPED), result)
        assertThrows(IOException::class.java) { readLyricPcm(2, { 3 }, { _, _, _ -> true }, {}) }
    }
}
