package com.moriafly.universeplayer.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConvolutionTest {
    @Test
    fun measuresResponseAtTheOutputRateAndRejectsLongOrSilentInputs() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("impulse-test-", ".wav", context.cacheDir)
        try {
            val samples = ByteBuffer.allocate(4_800 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            samples.putShort(480 * Short.SIZE_BYTES, 16_384.toShort())
            file.writeBytes(pcmWav(samples.array(), channels = 1))
            val uri = Uri.fromFile(file)
            assertEquals(48_000, ImpulseResponse.inspect(context.contentResolver, uri).sampleRateHz)
            val resampled = decodeImpulseResponse(context.contentResolver, uri, sampleRateHz = 24_000)
            assertEquals(24_000, resampled.format.sampleRateHz)
            assertEquals(1, resampled.format.channels)
            assertEquals(2_400, resampled.samples.size)
            assertEquals(240, resampled.samples.indices.maxBy { abs(resampled.samples[it]) })

            file.writeBytes(pcmWav(ByteArray(16_000 * 2), sampleRateHz = 16_000, channels = 1))
            assertTrue(runCatching { ImpulseResponse.inspect(context.contentResolver, uri) }.exceptionOrNull() is IOException)

            val longResponse = ByteArray((6 * 16_000 + 1) * Short.SIZE_BYTES)
            longResponse[1] = 32
            file.writeBytes(pcmWav(longResponse, sampleRateHz = 16_000, channels = 1))
            assertTrue(runCatching { ImpulseResponse.inspect(context.contentResolver, uri) }.exceptionOrNull() is IOException)
        } finally {
            file.delete()
        }
    }

    @Test
    fun pcmPlaybackAppliesAndBypassesTheResponseWithoutReloadingTheTrack() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val song = File.createTempFile("convolution-song-", ".wav", context.cacheDir)
        val impulse = File.createTempFile("convolution-ir-", ".wav", context.cacheDir)
        val rate = 48_000
        val tone = ByteBuffer.allocate(rate * 8 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(rate * 8) { frame ->
            tone.putShort((sin(2.0 * PI * frame * 375 / rate) * 16_000).toInt().toShort())
        }
        song.writeBytes(pcmWav(tone.array(), channels = 1))
        val response = ByteBuffer.allocate(8_192 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        response.putShort(4_096 * Short.SIZE_BYTES, 8_192.toShort())
        impulse.writeBytes(pcmWav(response.array(), channels = 1))
        val profile = ImpulseResponse.inspect(context.contentResolver, Uri.fromFile(impulse))
        val player = withContext(Dispatchers.Main) { AudioPlayer(context).apply { setUsesAudioFocus(false) } }
        val observer = launch { player.spectrumLevels.collect {} }
        try {
            withContext(Dispatchers.Main) {
                player.load(Uri.fromFile(song))
                player.play()
            }
            val dry = withTimeout(3_000) { player.spectrumLevels.first { (it?.maxOrNull() ?: 0f) > 0.85f } }!!
                .maxOrNull()!!
            val before = player.state.value.positionMillis
            withContext(Dispatchers.Main) { player.setConvolution(ConvolutionSettings(profile, enabled = true)) }
            withTimeout(4_000) {
                player.spectrumLevels.first { levels -> (levels?.maxOrNull() ?: 0f) in dry - 0.22f..dry - 0.14f }
            }
            assertEquals(PlaybackPhase.PLAYING, player.state.value.phase)
            assertTrue(player.state.value.positionMillis >= before)
            withContext(Dispatchers.Main) { player.setConvolution(ConvolutionSettings(profile, enabled = false)) }
            withTimeout(3_000) { player.spectrumLevels.first { (it?.maxOrNull() ?: 0f) > dry - 0.04f } }
            assertEquals(PlaybackPhase.PLAYING, player.state.value.phase)
        } finally {
            observer.cancel()
            withContext(Dispatchers.Main) { player.close() }
            song.delete()
            impulse.delete()
        }
    }
}
