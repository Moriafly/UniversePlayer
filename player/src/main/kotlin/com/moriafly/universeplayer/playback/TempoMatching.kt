package com.moriafly.universeplayer.playback

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.expm1
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class PreparedIntro(
    val samples: ByteBuffer,
    val firstMediaFrame: Int,
    val cue: CrossfadeCue?,
    val tempo: IntroTempo? = null,
)

internal class IntroTempo(
    private val speed: Double,
    private val steadyFrames: Int,
    private val rampFrames: Int,
    private val inputFrames: Int,
    val outputFrames: Int,
) {
    private val speedChange = 1.0 - speed
    private val steadyOutput = steadyFrames / speed
    private val rampOutput = rampFrames / speedChange * ln(1.0 / speed)
    private val nominalOutput = steadyOutput + rampOutput + inputFrames - steadyFrames - rampFrames

    fun mediaFramesAfter(output: Long): Long {
        if (output >= outputFrames) {
            return inputFrames + output - outputFrames
        }
        val elapsed = output.coerceAtLeast(0) * nominalOutput / outputFrames
        val media = when {
            elapsed <= steadyOutput -> elapsed * speed
            elapsed <= steadyOutput + rampOutput -> {
                val rampElapsed = elapsed - steadyOutput
                steadyFrames + rampFrames * speed * expm1(speedChange * rampElapsed / rampFrames) / speedChange
            }
            else -> steadyFrames + rampFrames + elapsed - steadyOutput - rampOutput
        }
        return media.roundToLong().coerceIn(0, inputFrames.toLong())
    }

    fun mediaSpeedAfter(output: Long): Float {
        if (output >= outputFrames) {
            return 1f
        }
        val scale = nominalOutput / outputFrames
        val elapsed = output.coerceAtLeast(0) * scale
        val rate = when {
            elapsed <= steadyOutput -> speed
            elapsed < steadyOutput + rampOutput -> speed * (1 + expm1(speedChange * (elapsed - steadyOutput) / rampFrames))
            else -> 1.0
        }
        return (rate * scale).toFloat()
    }
}

internal object TempoMatching {
    private const val RAMP_MILLIS = 900L
    private const val SETTLE_MILLIS = 160L
    private const val SPLICE_MILLIS = 16L
    const val RETURN_MILLIS = RAMP_MILLIS + SETTLE_MILLIS

    fun prepare(raw: ByteBuffer, format: DecodedFormat.Pcm, cue: CrossfadeCue?): PreparedIntro {
        val stride = format.channels * Float.SIZE_BYTES
        val frames = raw.remaining() / stride
        val skip = ((cue?.skipIntroMillis ?: 0) * format.sampleRateHz / 1_000).toInt().coerceIn(0, frames / 2)
        val source = raw.duplicate().apply { position(raw.position() + skip * stride) }.slice()
        if (cue == null || cue.incomingSpeed == 1.0) {
            return PreparedIntro(source, skip, cue)
        }

        val speed = cue.incomingSpeed
        val steadyFrames = (cue.overlapMillis * format.sampleRateHz / 1_000.0 * speed).roundToInt()
        val rampFrames = (RAMP_MILLIS * format.sampleRateHz / 1_000).toInt()
        val settleFrames = (SETTLE_MILLIS * format.sampleRateHz / 1_000).toInt()
        val inputFrames = steadyFrames + rampFrames + settleFrames
        val rawFrames = source.remaining() / stride
        val tailFrames = rawFrames - inputFrames
        if (tailFrames < 0) {
            return fallback(source, skip, cue)
        }
        val maxProcessedFrames = ceil(inputFrames / minOf(speed, 1.0)).toInt() + format.sampleRateHz / 5
        val adjusted = ByteBuffer.allocateDirect((maxProcessedFrames + tailFrames) * stride).order(ByteOrder.nativeOrder())
        val input = source.duplicate().apply { limit(inputFrames * stride) }.slice()
        val output = adjusted.duplicate().apply { limit(maxProcessedFrames * stride) }.slice()
        val outputFrames = try {
            NativePlayer.stretchTempo(
                input = input,
                output = output,
                sampleRateHz = format.sampleRateHz,
                channels = format.channels,
                initialSpeed = speed,
                steadyFrames = steadyFrames,
                rampFrames = rampFrames,
            )
        } catch (_: IOException) {
            return fallback(source, skip, cue)
        }
        val spliceFrames = (SPLICE_MILLIS * format.sampleRateHz / 1_000).toInt()
        if (outputFrames <= spliceFrames || inputFrames <= spliceFrames) {
            return fallback(source, skip, cue)
        }
        splice(input, adjusted, format.channels, inputFrames, outputFrames, spliceFrames)
        val suffix = source.duplicate().apply { position(inputFrames * stride) }
        adjusted.position(outputFrames * stride)
        adjusted.put(suffix)
        adjusted.flip()
        return PreparedIntro(
            samples = adjusted,
            firstMediaFrame = skip,
            cue = cue,
            tempo = IntroTempo(speed, steadyFrames, rampFrames, inputFrames, outputFrames),
        )
    }

    private fun fallback(source: ByteBuffer, skip: Int, cue: CrossfadeCue): PreparedIntro = PreparedIntro(
        samples = source,
        firstMediaFrame = skip,
        cue = cue.copy(overlapMillis = minOf(1_500, cue.overlapMillis), incomingSpeed = 1.0),
    )

    private fun splice(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        inputFrames: Int,
        outputFrames: Int,
        spliceFrames: Int,
    ) {
        val raw = input.order(ByteOrder.nativeOrder()).asFloatBuffer()
        val warped = output.asFloatBuffer()
        repeat(spliceFrames) { frame ->
            val weight = (frame + 1f) / spliceFrames
            val inputIndex = (inputFrames - spliceFrames + frame) * channels
            val outputIndex = (outputFrames - spliceFrames + frame) * channels
            repeat(channels) { channel ->
                val original = raw.get(inputIndex + channel)
                val index = outputIndex + channel
                warped.put(index, warped.get(index) * (1f - weight) + original * weight)
            }
        }
    }
}
