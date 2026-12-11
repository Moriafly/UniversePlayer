package com.moriafly.universeplayer.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.pow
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
class PcmDynamicsTest {
    @Test
    fun compressorLinksStereoAndAppliesAttackReleaseAndMakeupAtTheConfiguredRatio() {
        val eq = PcmEqualizer(PlaybackFormat.Pcm(48_000, 2, false))
        val profile = EqualizerProfile(
            enabled = false,
            compressor = CompressorSettings(enabled = true, thresholdDb = -18.0, ratio = 3.0, makeupGainDb = 2.0),
        )
        val high = fromDb(-6.0)
        val loud = stereoFrames(48_000, high, -high / 2)
        eq.apply(loud, profile, 1.0)
        assertEquals(high, loud.getFloat(0), 0.002f)
        assertEquals(fromDb(-12.0), loud.getFloat(loud.limit() - 8), 0.0001f)
        assertEquals(-fromDb(-12.0) / 2, loud.getFloat(loud.limit() - 4), 0.0001f)

        val quietInput = fromDb(-35.0)
        val quiet = stereoFrames(96_000, quietInput, quietInput)
        eq.apply(quiet, profile, 1.0)
        assertTrue(quiet.getFloat(0) < quietInput / 1.8f)
        assertEquals(fromDb(-33.0), quiet.getFloat(quiet.limit() - 4), 0.0001f)
    }

    @Test
    fun softKneeStartsReductionAroundTheThresholdAndLimiterNeverExceedsTheCeiling() {
        val settings = CompressorSettings(enabled = true, thresholdDb = -24.0, ratio = 4.0, kneeDb = 12.0)
        val input = fromDb(-24.0)
        val knee = stereoFrames(24_000, input, input)
        val format = PlaybackFormat.Pcm(48_000, 2, false)
        PcmEqualizer(format).apply(knee, EqualizerProfile(compressor = settings), 1.0)
        assertEquals(fromDb(-25.125), knee.getFloat(knee.limit() - 8), 0.00002f)

        fun limitedRelease(release: Double): Float {
            val processor = PcmEqualizer(format)
            val limiter = PeakLimiterSettings(enabled = true, inputGainDb = 6.0, ceilingDb = -6.0, releaseMillis = release)
            val profile = EqualizerProfile(enabled = false, peakLimiter = limiter)
            val transient = stereoFrames(1, 0.95f, -0.475f)
            processor.apply(transient, profile, 1.0)
            assertEquals(fromDb(-6.0), transient.getFloat(0), 0.00001f)
            assertEquals(-fromDb(-6.0) / 2, transient.getFloat(4), 0.00001f)
            val recovery = stereoFrames(2_400, 0.1f, 0.05f)
            processor.apply(recovery, profile, 1.0)
            return recovery.getFloat(recovery.limit() - 8)
        }
        assertTrue(limitedRelease(20.0) - limitedRelease(300.0) > 0.08f)
    }

    @Test
    fun audioPlayerAppliesDynamicsToOutputPcmWithoutReloadingTheSong(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("dynamics-test-", ".wav", context.cacheDir)
        val rate = 48_000
        val tone = ByteBuffer.allocate(rate * 8 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(rate * 8) { frame ->
            tone.putShort((sin(2.0 * PI * frame * 375 / rate) * 20_000).toInt().toShort())
        }
        file.writeBytes(pcmWav(tone.array(), channels = 1))
        val player = withContext(Dispatchers.Main) { AudioPlayer(context).apply { setUsesAudioFocus(false) } }
        val observer = launch { player.spectrumLevels.collect {} }
        try {
            withContext(Dispatchers.Main) {
                player.load(Uri.fromFile(file))
                player.play()
            }
            withTimeout(3_000) { player.spectrumLevels.first { (it?.maxOrNull() ?: 0f) > 0.9f } }
            val originalPosition = player.state.value.positionMillis
            val profile = EqualizerProfile(compressor = CompressorSettings(enabled = true, thresholdDb = -36.0, ratio = 8.0))
            withContext(Dispatchers.Main) { player.setEqualizer(profile) }
            withTimeout(3_000) { player.spectrumLevels.first { (it?.maxOrNull() ?: 0f) in 0.45f..0.7f } }
            assertEquals(PlaybackPhase.PLAYING, player.state.value.phase)
            assertTrue(player.state.value.positionMillis >= originalPosition)
            withContext(Dispatchers.Main) { player.setEqualizer(EqualizerProfile()) }
            withTimeout(3_000) { player.spectrumLevels.first { (it?.maxOrNull() ?: 0f) > 0.9f } }
        } finally {
            observer.cancel()
            withContext(Dispatchers.Main) { player.close() }
            file.delete()
        }
    }

    private fun fromDb(value: Double): Float = 10.0.pow(value / 20.0).toFloat()

    private fun stereoFrames(count: Int, left: Float, right: Float): ByteBuffer =
        ByteBuffer.allocate(count * 2 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).apply {
            repeat(count) { putFloat(left).putFloat(right) }
            flip()
        }
}
