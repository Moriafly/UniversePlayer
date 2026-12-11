package com.moriafly.universeplayer.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow

internal class PcmCrossfeed private constructor(private val sampleRateHz: Int, initial: CrossfeedSettings) {
    private var selected = initial
    private var target = coefficients(initial)
    private val current = target.copyOf()
    private val step = DoubleArray(current.size)
    private val transitionFrames = (sampleRateHz * 12 / 1_000).coerceAtLeast(1)
    private var framesRemaining = 0
    private var leftFarEar = 0.0
    private var rightFarEar = 0.0
    private var leftShelf = 0.0
    private var rightShelf = 0.0

    fun apply(buffer: ByteBuffer, settings: CrossfeedSettings): Boolean {
        if (settings != selected) configure(settings)
        if (!selected.enabled && framesRemaining == 0) return false

        val samples = buffer.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        if (samples.remaining() < 2) return false
        for (leftIndex in 0 until samples.limit() - 1 step 2) {
            val rightIndex = leftIndex + 1
            val leftSample = samples[leftIndex]
            val rightSample = samples[rightIndex]
            val left = if (leftSample.isFinite()) leftSample.toDouble() else 0.0
            val right = if (rightSample.isFinite()) rightSample.toDouble() else 0.0

            // The near ear gets a bass shelf. The far ear receives the delayed low-pass signal.
            leftFarEar += current[FarEarAlpha] * (left - leftFarEar)
            rightFarEar += current[FarEarAlpha] * (right - rightFarEar)
            leftShelf += current[ShelfAlpha] * (left - leftShelf)
            rightShelf += current[ShelfAlpha] * (right - rightShelf)
            val leftOut = current[Direct] * left - current[BassCut] * leftShelf + current[Feed] * rightFarEar
            val rightOut = current[Direct] * right - current[BassCut] * rightShelf + current[Feed] * leftFarEar
            samples.put(leftIndex, leftOut.toFloat())
            samples.put(rightIndex, rightOut.toFloat())

            if (framesRemaining > 0 && advanceTransition() && !selected.enabled) {
                leftFarEar = 0.0
                rightFarEar = 0.0
                leftShelf = 0.0
                rightShelf = 0.0
                break
            }
        }
        return true
    }

    private fun configure(settings: CrossfeedSettings) {
        val wasBypassed = !selected.enabled && framesRemaining == 0
        selected = settings
        target = coefficients(settings)
        if (wasBypassed) {
            current[FarEarAlpha] = target[FarEarAlpha]
            current[ShelfAlpha] = target[ShelfAlpha]
            if (!settings.enabled) return
        }
        framesRemaining = transitionFrames
        for (index in current.indices) {
            step[index] = (target[index] - current[index]) / transitionFrames
        }
    }

    private fun advanceTransition(): Boolean {
        framesRemaining--
        if (framesRemaining == 0) {
            target.copyInto(current)
            return true
        }
        for (index in current.indices) current[index] += step[index]
        return false
    }

    private fun coefficients(settings: CrossfeedSettings): DoubleArray {
        val tuning = settings.preset.tuning ?: checkNotNull(CrossfeedPreset.DEFAULT.tuning)
        val mix = if (settings.enabled) settings.mixPercent / 100.0 else 0.0
        val farEar = 10.0.pow(tuning.farEarLevelDb / 20.0)
        val nearEarBass = 10.0.pow(tuning.nearEarBassDb / 20.0)
        val normalizedWet = mix / (farEar + nearEarBass)
        return doubleArrayOf(
            alpha(tuning.farEarCutoffHz),
            alpha(tuning.nearEarShelfHz),
            1.0 - mix + normalizedWet,
            normalizedWet * (1.0 - nearEarBass),
            normalizedWet * farEar,
        )
    }

    private fun alpha(cutoffHz: Double): Double = 1.0 - exp(-2.0 * PI * cutoffHz / sampleRateHz)

    companion object {
        private const val FarEarAlpha = 0
        private const val ShelfAlpha = 1
        private const val Direct = 2
        private const val BassCut = 3
        private const val Feed = 4

        fun forOutput(format: PlaybackFormat, initial: CrossfeedSettings): PcmCrossfeed? =
            if (format is PlaybackFormat.Pcm && format.channels == 2) {
                PcmCrossfeed(format.sampleRateHz, initial)
            } else {
                null
            }
    }
}
