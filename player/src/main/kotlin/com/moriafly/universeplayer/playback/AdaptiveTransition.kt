package com.moriafly.universeplayer.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

internal data class CrossfadeCue(
    val overlapMillis: Long,
    val skipIntroMillis: Long = 0,
    val trimTailMillis: Long = 0,
    val incomingSpeed: Double = 1.0,
)

internal object AdaptiveTransition {
    const val ANALYSIS_WINDOW_MILLIS = 12_000L
    const val SILENCE_LIMIT_MILLIS = 2_000L
    private const val STEP_MILLIS = 10

    fun plan(
        tail: ByteBuffer,
        intro: ByteBuffer,
        format: DecodedFormat.Pcm,
        maxOverlapMillis: Long,
    ): CrossfadeCue {
        val outgoing = profile(tail, format)
        val incoming = profile(intro, format)
        val skipIntro = incoming.quietEdge(start = true)
        val trimTail = outgoing.quietEdge(start = false)
        val outgoingBeat = outgoing.beat()
        val incomingBeat = incoming.beat()

        if (outgoingBeat != null && incomingBeat != null &&
            abs(outgoingBeat.period - incomingBeat.period) <= outgoingBeat.period * 0.08
        ) {
            val speed = incomingBeat.period.toDouble() / outgoingBeat.period
            val introBudget = incoming.durationMillis - skipIntro - if (speed == 1.0) 0 else TempoMatching.RETURN_MILLIS
            val fadeLimit = minOf(maxOverlapMillis, (introBudget / speed).toLong())
            val incomingBeatOffset = ((incomingBeat.nextAt(skipIntro) - skipIntro) / speed).roundToLong()
            for (beats in listOf(8, 4, 2)) {
                val desired = outgoingBeat.period * beats
                val cue = outgoing.durationMillis - trimTail - desired
                val alignment = Math.floorMod(cue + incomingBeatOffset - outgoingBeat.phase, outgoingBeat.period)
                if (cue > alignment && desired + alignment <= fadeLimit) {
                    return CrossfadeCue(desired + alignment, skipIntro, trimTail, speed)
                }
            }
        }

        val shorterFade = skipIntro >= 250 || trimTail >= 250 || (outgoingBeat != null && incomingBeat != null)
        return CrossfadeCue(
            overlapMillis = minOf(maxOverlapMillis, if (shorterFade) 1_500 else 2_500),
            skipIntroMillis = skipIntro,
            trimTailMillis = trimTail,
        )
    }

    private fun profile(buffer: ByteBuffer, format: DecodedFormat.Pcm): EnergyProfile {
        val samples = buffer.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        val framesPerWindow = (format.sampleRateHz * STEP_MILLIS / 1_000).coerceAtLeast(1)
        val sampleStride = (format.sampleRateHz / 4_000).coerceAtLeast(1)
        val windows = samples.remaining() / format.channels / framesPerWindow
        val energy = DoubleArray(windows) { index ->
            var squares = 0.0
            var count = 0
            for (frame in 0 until framesPerWindow step sampleStride) {
                val offset = (index * framesPerWindow + frame) * format.channels
                repeat(format.channels) { channel ->
                    val sample = samples.get(offset + channel).toDouble()
                    squares += sample * sample
                    count++
                }
            }
            sqrt(squares / count)
        }
        return EnergyProfile(energy)
    }

    private class EnergyProfile(private val energy: DoubleArray) {
        val durationMillis = energy.size * STEP_MILLIS.toLong()

        fun quietEdge(start: Boolean): Long {
            val peak = energy.maxOrNull() ?: return 0
            if (peak < 0.0005) {
                return 0
            }
            val threshold = (peak * 0.01).coerceIn(0.0001, 0.001)
            val from = if (start) energy.indexOfFirst { it > threshold } else energy.indexOfLast { it > threshold }
            val quiet = if (start) from else energy.lastIndex - from
            return (quiet * STEP_MILLIS.toLong()).coerceIn(0, SILENCE_LIMIT_MILLIS)
        }

        fun beat(): Beat? {
            if (energy.size < 400) {
                return null
            }
            val logEnergy = DoubleArray(energy.size) { ln(1 + 50 * energy[it]) }
            val onset = DoubleArray(energy.size) { index ->
                if (index < 3) {
                    0.0
                } else {
                    val baseline = (logEnergy[index - 3] + logEnergy[index - 2] + logEnergy[index - 1]) / 3
                    max(0.0, logEnergy[index] - baseline - 0.08)
                }
            }
            var bestLag = 0
            var bestScore = 0.52
            for (lag in 35..85) {
                var product = 0.0
                var earlier = 0.0
                var later = 0.0
                for (index in lag until onset.size) {
                    val before = onset[index - lag]
                    val after = onset[index]
                    product += before * after
                    earlier += before * before
                    later += after * after
                }
                val scale = sqrt(earlier * later)
                if (scale > 0.0001 && product / scale > bestScore + 0.015) {
                    bestScore = product / scale
                    bestLag = lag
                }
            }
            if (bestLag == 0) {
                return null
            }
            val phaseEnergy = DoubleArray(bestLag)
            onset.forEachIndexed { index, value -> phaseEnergy[index % bestLag] += value }
            val phase = phaseEnergy.indices.maxBy { phaseEnergy[it] }
            if (phaseEnergy[phase] < phaseEnergy.sum() * 0.16) {
                return null
            }
            return Beat(period = bestLag * STEP_MILLIS.toLong(), phase = phase * STEP_MILLIS.toLong())
        }
    }

    private data class Beat(val period: Long, val phase: Long) {
        fun nextAt(position: Long): Long = phase + Math.floorDiv(position - phase + period - 1, period) * period
    }
}
