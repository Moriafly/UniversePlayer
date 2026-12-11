package com.moriafly.universeplayer.playback

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

internal class PcmDynamics(
    private val sampleRateHz: Int,
) {
    private var compressor = CompressorSettings()
    private var limiter = PeakLimiterSettings()
    private var attack = coefficient(compressor.attackMillis)
    private var release = coefficient(compressor.releaseMillis)
    private var releaseLimiter = coefficient(limiter.releaseMillis)
    private var limiterInputGain = amplitude(limiter.inputGainDb)
    private var limiterCeiling = amplitude(limiter.ceilingDb)
    private var reductionDb = 0.0
    private var makeupDb = 0.0
    private var peakGain = 1.0
    private val transition = coefficient(8.0)

    val active: Boolean get() = compressor.enabled || limiter.enabled || reductionDb != 0.0 || makeupDb != 0.0

    fun configure(compressor: CompressorSettings, limiter: PeakLimiterSettings) {
        if (compressor != this.compressor) {
            this.compressor = compressor
            attack = coefficient(compressor.attackMillis)
            release = coefficient(compressor.releaseMillis)
        }
        if (limiter != this.limiter) {
            this.limiter = limiter
            releaseLimiter = coefficient(limiter.releaseMillis)
            limiterInputGain = amplitude(limiter.inputGainDb)
            limiterCeiling = amplitude(limiter.ceilingDb)
            if (!limiter.enabled) peakGain = 1.0
        }
    }

    fun frameGain(peak: Double): Double {
        val compressorGain = compressorGain(peak)
        if (!limiter.enabled) return compressorGain

        val inputGain = compressorGain * limiterInputGain
        val inputPeak = peak * inputGain
        val allowed = if (inputPeak > limiterCeiling) limiterCeiling / inputPeak else 1.0
        // 共用增益保留两个声道的相对电平，当前帧的峰值立即限制在设定上限
        peakGain = minOf(allowed, peakGain + (1.0 - peakGain) * releaseLimiter)
        return inputGain * peakGain
    }

    private fun compressorGain(peak: Double): Double {
        if (!compressor.enabled && reductionDb == 0.0 && makeupDb == 0.0) return 1.0
        val target = if (compressor.enabled && peak > 0.0) reductionFor(20.0 * log10(peak)) else 0.0
        val coefficient = when {
            !compressor.enabled -> transition
            target < reductionDb -> attack
            else -> release
        }
        reductionDb = smooth(reductionDb, target, coefficient)
        makeupDb = smooth(makeupDb, if (compressor.enabled) compressor.makeupGainDb else 0.0, transition)
        return amplitude(reductionDb + makeupDb)
    }

    private fun reductionFor(inputDb: Double): Double {
        val above = inputDb - compressor.thresholdDb
        val width = compressor.kneeDb
        val compression = 1.0 / compressor.ratio - 1.0
        return when {
            above <= -width / 2.0 -> 0.0
            above >= width / 2.0 -> above * compression
            else -> {
                val intoKnee = above + width / 2.0
                compression * intoKnee * intoKnee / (2.0 * width)
            }
        }
    }

    private fun coefficient(millis: Double): Double = 1.0 - exp(-1_000.0 / (millis * sampleRateHz))

    private fun smooth(current: Double, target: Double, coefficient: Double): Double =
        if (abs(target - current) < 0.0001) target else current + (target - current) * coefficient

    private fun amplitude(db: Double): Double = 10.0.pow(db / 20.0)
}
