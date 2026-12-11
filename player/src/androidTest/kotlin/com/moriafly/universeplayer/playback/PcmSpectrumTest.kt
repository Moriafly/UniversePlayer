package com.moriafly.universeplayer.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PcmSpectrumTest {
    @Test
    fun fftSeparatesLowAndHighTonesAndDoesNotCancelOppositeStereoChannels() {
        val format = SpectrumFormat(sampleRateHz = 48_000, channels = 2)
        val analysis = SpectrumAnalysis(format)
        fun tone(hz: Int, polarity: Int): FloatArray = FloatArray(format.sampleCount) { sample ->
            val signal = sin(2 * PI * (sample / 2) * hz / format.sampleRateHz).toFloat()
            if (sample % 2 == 0) signal else signal * polarity
        }
        val low = analysis.levels(tone(375, 1))
        val opposite = analysis.levels(tone(375, -1))
        val high = analysis.levels(tone(6_000, -1))
        assertEquals(32, low.size)
        assertTrue(low.strongestBand() in 10..14)
        assertTrue(high.strongestBand() in 24..27)
        assertTrue((low.maxOrNull() ?: 0f) > 0.95f)
        for (band in low.indices) assertEquals(low[band], opposite[band], 0.002f)
        assertTrue(analysis.levels(FloatArray(format.sampleCount)).all { it == 0f })
    }

    @Test
    fun playingPublishesTheWrittenPcmAndPauseAndSeekDoNotReuseOldFrames() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = File.createTempFile("spectrum-signal", ".wav", context.cacheDir)
        val rate = 48_000
        val pcm = ByteBuffer.allocate(rate * 4 * 2 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(rate * 4) { frame ->
            val hz = if (frame < rate * 2) 375 else 6_000
            val value = (sin(2 * PI * frame * hz / rate) * 20_000).toInt()
            pcm.putShort(value.toShort()).putShort((-value).toShort())
        }
        audio.writeBytes(pcmWav(pcm.array(), sampleRateHz = rate))
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply { setUsesAudioFocus(false) }
        }
        val observer = launch { player.spectrumLevels.collect {} }
        try {
            withContext(Dispatchers.Main) {
                player.load(Uri.fromFile(audio))
                player.play()
            }
            withTimeout(3_000) { player.spectrumLevels.first { it != null && it.strongestBand() in 10..14 } }
            withContext(Dispatchers.Main) { player.pause() }
            assertNull(player.spectrumLevels.value)
            delay(160)
            assertNull(player.spectrumLevels.value)

            withContext(Dispatchers.Main) {
                player.seekTo(2_250)
                assertNull(player.spectrumLevels.value)
                player.play()
            }
            withTimeout(3_000) { player.spectrumLevels.first { it != null && it.strongestBand() in 24..27 } }
            observer.cancelAndJoin()
            withTimeout(1_000) {
                while (player.spectrumLevels.value != null) delay(20)
            }
        } finally {
            observer.cancel()
            withContext(Dispatchers.Main) { player.close() }
            audio.delete()
        }
    }

    private fun FloatArray.strongestBand(): Int = indices.maxBy { this[it] }
}
