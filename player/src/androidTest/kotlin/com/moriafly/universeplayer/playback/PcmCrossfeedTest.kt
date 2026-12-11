package com.moriafly.universeplayer.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmCrossfeedTest {
    @Test
    fun matchesThePresetsLowFrequencyBalanceAtSupportedRates() {
        val variants = listOf(
            Triple(CrossfeedPreset.GENTLE, 500.0, 0.30387123),
            Triple(CrossfeedPreset.DEFAULT, 500.0, 0.37330092),
            Triple(CrossfeedPreset.STRONG, 700.0, 0.41450132),
        )
        for (rate in listOf(44_100, 48_000, 192_000)) {
            for ((preset, cutoff, expectedFeed) in variants) {
                val settings = CrossfeedSettings(preset)
                val filter = stereoFilter(settings, rate)
                val frames = rate / 10
                val output = filter.process(FloatArray(frames * 2) { if (it % 2 == 0) 1f else 0f }, settings)
                assertEquals(expectedFeed * (1.0 - exp(-2 * PI * cutoff / rate)), output[1].toDouble(), 0.000001)
                assertEquals(expectedFeed, output.last().toDouble(), 0.000001)
                assertEquals(1.0, (output[output.lastIndex - 1] + output.last()).toDouble(), 0.000001)
            }
        }
    }

    @Test
    fun attenuatesHighFrequenciesInTheOppositeEarAndKeepsStateAcrossBlocks() {
        val settings = CrossfeedSettings(CrossfeedPreset.DEFAULT)
        val frames = 9_600
        val input = FloatArray(frames * 2) { index ->
            if (index % 2 == 0) (sin(2 * PI * 100 * (index / 2) / 48_000) + sin(2 * PI * 8_000 * (index / 2) / 48_000)).toFloat() / 2
            else 0f
        }
        val whole = stereoFilter(settings).process(input, settings)
        val split = stereoFilter(settings).let {
            it.process(input.copyOfRange(0, 7_994), settings) + it.process(input.copyOfRange(7_994, input.size), settings)
        }
        assertArrayEquals(whole, split, 0f)
        fun component(hz: Int): Double {
            var aligned = 0.0
            for (frame in 4_800 until frames) {
                aligned += sin(2 * PI * hz * frame / 48_000) * whole[frame * 2 + 1]
            }
            return abs(aligned)
        }
        assertTrue(component(100) > component(8_000) * 10)
    }

    @Test
    fun blendInterpolatesTheDrySignalAndBypassLeavesTheBufferUntouched() {
        val stronger = CrossfeedSettings(CrossfeedPreset.STRONG)
        val partial = stronger.copy(mixPercent = 35)
        val dry = FloatArray(1_024) { if (it % 2 == 0) 0.75f else -0.25f }
        val full = stereoFilter(stronger).process(dry, stronger)
        val blended = stereoFilter(partial).process(dry, partial)
        for (index in dry.indices) {
            assertEquals(dry[index] * 0.65 + full[index] * 0.35, blended[index].toDouble(), 0.000001)
        }
        for (disabled in listOf(CrossfeedSettings(), stronger.copy(mixPercent = 0))) {
            val buffer = bufferOf(dry)
            assertFalse(stereoFilter(disabled).apply(buffer, disabled))
            assertArrayEquals(dry, buffer.toSamples(), 0f)
        }
        assertNull(PcmCrossfeed.forOutput(PlaybackFormat.Pcm(48_000, 1, false), stronger))
        assertNull(PcmCrossfeed.forOutput(PlaybackFormat.Pcm(48_000, 6, false), stronger))
        assertNull(PcmCrossfeed.forOutput(PlaybackFormat.Dop(176_400, 2), stronger))
        assertNull(PcmCrossfeed.forOutput(PlaybackFormat.NativeDsd(2_822_400, 2), stronger))
    }

    @Test
    fun transitionsBetweenActivePresetsAndBackToDryWithoutSampleJumps() {
        val off = CrossfeedSettings()
        val filter = stereoFilter(off)
        val dry = FloatArray(2_048) { if (it % 2 == 0) 0.75f else -0.25f }
        var previous = dry
        for (preset in listOf(CrossfeedPreset.STRONG, CrossfeedPreset.GENTLE, CrossfeedPreset.OFF)) {
            val output = filter.process(dry, CrossfeedSettings(preset))
            assertEquals(previous[previous.lastIndex - 1], output[0], 0.0001f)
            assertEquals(previous.last(), output[1], 0.0001f)
            for (index in 2 until output.size) {
                assertTrue(abs(output[index] - output[index - 2]) < 0.004f)
            }
            previous = output
        }
        assertEquals(dry.last(), previous.last(), 0f)
        val following = bufferOf(dry)
        assertFalse(filter.apply(following, off))
    }

    private fun stereoFilter(settings: CrossfeedSettings, rate: Int = 48_000): PcmCrossfeed =
        checkNotNull(PcmCrossfeed.forOutput(PlaybackFormat.Pcm(rate, 2, false), settings))

    private fun PcmCrossfeed.process(input: FloatArray, settings: CrossfeedSettings): FloatArray {
        val buffer = bufferOf(input)
        apply(buffer, settings)
        assertEquals(0, buffer.position())
        return buffer.toSamples()
    }

    private fun bufferOf(samples: FloatArray): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).apply {
            asFloatBuffer().put(samples)
        }

    private fun ByteBuffer.toSamples() = FloatArray(remaining() / Float.SIZE_BYTES).also { asFloatBuffer().get(it) }
}
