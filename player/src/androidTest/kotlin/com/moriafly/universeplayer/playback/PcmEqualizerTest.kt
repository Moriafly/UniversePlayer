package com.moriafly.universeplayer.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PcmEqualizerTest {
    @Test
    fun appliesTheParametricGainAroundTheSelectedFrequency() {
        val profile = EqualizerProfile(
            mode = EqualizerMode.PARAMETRIC,
            bands = listOf(EqualizerBand(frequencyHz = 1_000.0, gainDb = 12.0, q = 4.0)),
        )
        assertEquals(12.0, sampledGain(profile, 1_000), 0.015)
        assertEquals(0.0, sampledGain(profile, 125), 0.03)
        assertEquals(0.0, sampledGain(profile.copy(enabled = false), 1_000), 0.001)
    }

    @Test
    fun combinesHeadroomWithManualPreampAndSkipsBandsAboveNyquist() {
        val bell = EqualizerBand(frequencyHz = 1_000.0, gainDb = 12.0, q = 4.0)
        val aboveNyquist = EqualizerBand(frequencyHz = 18_000.0, gainDb = 22.0)
        val profile = EqualizerProfile(
            mode = EqualizerMode.PARAMETRIC,
            bands = listOf(bell, bell, aboveNyquist),
            preampDb = -6.0,
            automaticHeadroom = true,
        )
        val response = equalizerResponse(profile, 16_000)
        assertEquals(1, response.unsupportedBands)
        assertEquals(-24.0, response.effectivePreampDb, 0.02)
        assertEquals(0.0, response.peakGainDb, 0.02)
        assertEquals(0.0, sampledGain(profile, 1_000, 16_000), 0.02)
        assertEquals(-30.0, equalizerResponse(profile.copy(preampDb = -30.0), 16_000).effectivePreampDb, 0.01)
    }

    @Test
    fun peakLimiterLinksChannelsAndLeavesThePcmBufferPositionIntact() {
        val output = ByteBuffer.allocate(16).order(ByteOrder.nativeOrder())
        output.putFloat(-0.125f).putFloat(0.8f).putFloat(0.4f).putFloat(0f)
        output.flip()
        output.position(4)
        output.limit(12)
        PcmEqualizer(PlaybackFormat.Pcm(48_000, 2, false))
            .apply(output, EqualizerProfile(preampDb = 12.0, limiter = true), 1.0)
        assertEquals(4, output.position())
        assertEquals(-0.125f, output.getFloat(0), 0f)
        assertTrue(output.getFloat(4) in 0.96f..0.97f)
        assertEquals(output.getFloat(4) / 2, output.getFloat(8), 0.0001f)
    }

    private fun sampledGain(profile: EqualizerProfile, frequencyHz: Int, rate: Int = 48_000): Double {
        val buffer = ByteBuffer.allocate(rate * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        var inputPower = 0.0
        repeat(rate) { sample ->
            val value = 0.05 * sin(2 * PI * sample * frequencyHz / rate)
            buffer.putFloat(value.toFloat())
            if (sample >= rate / 2) inputPower += value * value
        }
        buffer.flip()
        PcmEqualizer(PlaybackFormat.Pcm(rate, 1, false)).apply(buffer, profile, 1.0)
        var outputPower = 0.0
        for (sample in rate / 2 until rate) {
            val value = buffer.getFloat(sample * Float.SIZE_BYTES).toDouble()
            outputPower += value * value
        }
        return 10 * log10(outputPower / inputPower)
    }
}
