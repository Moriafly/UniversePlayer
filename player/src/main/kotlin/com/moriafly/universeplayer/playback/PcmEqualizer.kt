package com.moriafly.universeplayer.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow

internal class PcmEqualizer(private val format: PlaybackFormat.Pcm) {
    private var profile: EqualizerProfile? = null
    private var current = Chain(emptyList(), 1.0, format.channels)
    private var outgoing: Chain? = null
    private val transitionFrames = (format.sampleRateHz * 8 / 1_000).coerceAtLeast(1)
    private var remaining = 0
    private val frame = DoubleArray(format.channels)
    private val dynamics = PcmDynamics(format.sampleRateHz)

    fun apply(buffer: ByteBuffer, settings: EqualizerProfile, amplitude: Double, forceClamp: Boolean = false) {
        if (settings != profile) {
            if (settings.changesFilters(profile)) {
                val plan = EqualizerPlan(settings, format.sampleRateHz)
                val gain = 10.0.pow(plan.preampDb / 20.0)
                if (current.coefficients != plan.coefficients || current.gain != gain) {
                    outgoing = current.takeIf { profile != null }
                    remaining = transitionFrames
                    current = Chain(plan.coefficients, gain, format.channels)
                }
            }
            dynamics.configure(settings.compressor, settings.effectivePeakLimiter)
            profile = settings
        }
        val processDynamics = dynamics.active
        if (current.isUnity && outgoing == null && !processDynamics && amplitude == 1.0 && !forceClamp) return

        val samples = buffer.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (offset in 0 until samples.limit() - (format.channels - 1) step format.channels) {
            val previous = outgoing
            val blend = 1.0 - remaining.toDouble() / transitionFrames
            var peak = 0.0
            for (channel in frame.indices) {
                val sample = samples.get(offset + channel).toDouble()
                val input = if (sample.isFinite()) sample * amplitude else 0.0
                val next = current.process(channel, input)
                val output = if (previous == null) next else {
                    val old = previous.process(channel, input)
                    old + (next - old) * blend
                }
                frame[channel] = output
                if (processDynamics) peak = maxOf(peak, abs(output))
            }
            if (previous != null && --remaining == 0) outgoing = null
            val dynamicsGain = if (processDynamics) dynamics.frameGain(peak) else 1.0
            for (channel in frame.indices) {
                samples.put(offset + channel, (frame[channel] * dynamicsGain).coerceIn(-1.0, 1.0).toFloat())
            }
        }
    }

    private fun EqualizerProfile.changesFilters(previous: EqualizerProfile?): Boolean =
        previous == null || enabled != previous.enabled || mode != previous.mode ||
            graphicGains != previous.graphicGains || bands != previous.bands ||
            preampDb != previous.preampDb || automaticHeadroom != previous.automaticHeadroom

    private class Chain(val coefficients: List<Biquad>, val gain: Double, channels: Int) {
        private val filters = coefficients.map { Filter(it, channels) }
        val isUnity = filters.isEmpty() && gain == 1.0

        fun process(channel: Int, input: Double): Double {
            var value = input * gain
            for (filter in filters) value = filter.process(channel, value)
            return value
        }
    }

    private class Filter(private val coefficients: Biquad, channels: Int) {
        private val delay1 = DoubleArray(channels)
        private val delay2 = DoubleArray(channels)

        fun process(channel: Int, input: Double): Double {
            val output = coefficients.b0 * input + delay1[channel]
            delay1[channel] = coefficients.b1 * input - coefficients.a1 * output + delay2[channel]
            delay2[channel] = coefficients.b2 * input - coefficients.a2 * output
            return output
        }
    }
}
