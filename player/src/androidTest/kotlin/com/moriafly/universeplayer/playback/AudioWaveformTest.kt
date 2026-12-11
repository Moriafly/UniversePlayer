package com.moriafly.universeplayer.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioWaveformTest {
    @Test
    fun binsFollowTrackOrderAndRetainOppositeStereoChannels() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = File.createTempFile("ordered-peaks", ".wav", context.cacheDir)
        val sampleRate = 48_000
        val amplitudes = intArrayOf(6_554, 24_576, 13_107)
        try {
            val pcm = ByteBuffer.allocate(amplitudes.size * sampleRate * 2 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            for (amplitude in amplitudes) {
                repeat(sampleRate) { frame ->
                    val tone = if (frame in 480 until sampleRate - 480) sin(2.0 * PI * frame / 48) else 0.0
                    val sample = (amplitude * tone).toInt()
                    pcm.putShort(sample.toShort()).putShort((-sample).toShort())
                }
            }
            fixture.writeBytes(pcmWav(pcm.array(), sampleRateHz = sampleRate))
            val resolver = context.contentResolver
            val uri = Uri.fromFile(fixture)
            val whole = checkNotNull(inspectAudioWaveform(resolver, uri, bins = 3))
            assertEquals(3, whole.size)
            assertEquals(0.2f, whole[0], 0.02f)
            assertEquals(0.75f, whole[1], 0.02f)
            assertEquals(0.4f, whole[2], 0.02f)

            val segment = checkNotNull(inspectAudioWaveform(resolver, uri, PlaybackRange(1_000, 2_000), bins = 4))
            assertEquals(4, segment.size)
            assertTrue(segment.all { it in 0.73f..0.77f })
        } finally {
            fixture.delete()
        }
    }

    @Test
    fun silentAudioProducesZeroPeaks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("silent-peaks", ".wav", context.cacheDir)
        try {
            file.writeBytes(pcmWav(ByteArray(48_000 * 4)))
            val peaks = checkNotNull(inspectAudioWaveform(context.contentResolver, Uri.fromFile(file), bins = 19))
            assertEquals(19, peaks.size)
            assertTrue(peaks.all { it == 0f })
        } finally {
            file.delete()
        }
    }
}
