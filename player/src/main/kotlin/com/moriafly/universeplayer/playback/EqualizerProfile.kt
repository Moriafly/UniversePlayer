package com.moriafly.universeplayer.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

val equalizerFrequencies = listOf(60, 230, 910, 3_600, 14_000)

enum class EqualizerMode { GRAPHIC, PARAMETRIC }

enum class EqualizerFilter(val usesGain: Boolean = false) {
    PEAKING(true),
    LOW_SHELF(true),
    HIGH_SHELF(true),
    LOW_PASS,
    HIGH_PASS,
    BAND_PASS,
    NOTCH,
    ALL_PASS,
}

data class EqualizerBand(
    val filter: EqualizerFilter = EqualizerFilter.PEAKING,
    val frequencyHz: Double = 1_000.0,
    val gainDb: Double = 0.0,
    val q: Double = 1.0,
    val enabled: Boolean = true,
) {
    init {
        require(frequencyHz in FrequencyRange)
        require(gainDb in GainRange)
        require(q in QRange)
    }

    companion object {
        val FrequencyRange = 10.0..40_000.0
        val GainRange = -24.0..24.0
        val QRange = 0.1..30.0
    }
}

data class EqualizerProfile(
    val enabled: Boolean = true,
    val mode: EqualizerMode = EqualizerMode.GRAPHIC,
    val graphicGains: List<Int> = List(equalizerFrequencies.size) { 0 },
    val bands: List<EqualizerBand> = emptyList(),
    val preampDb: Double = 0.0,
    val automaticHeadroom: Boolean = false,
    val limiter: Boolean = false,
    val compressor: CompressorSettings = CompressorSettings(),
    val peakLimiter: PeakLimiterSettings? = null,
) {
    init {
        require(graphicGains.size == equalizerFrequencies.size && graphicGains.all { it in -12..12 })
        require(bands.size <= MaxBands)
        require(preampDb in PreampRange)
    }

    /**
     * 旧预设中的限幅开关依附于均衡器状态，动态处理页保存的限幅设置可独立生效
     */
    val effectivePeakLimiter: PeakLimiterSettings
        get() = peakLimiter ?: PeakLimiterSettings(enabled = enabled && limiter)

    /** Keeps the frequency and Q of the original graphic equalizer. */
    val selectedBands: List<EqualizerBand>
        get() = when (mode) {
            EqualizerMode.GRAPHIC -> equalizerFrequencies.zip(graphicGains) { hz, db ->
                EqualizerBand(frequencyHz = hz.toDouble(), gainDb = db.toDouble())
            }
            EqualizerMode.PARAMETRIC -> bands
        }

    companion object {
        const val MaxBands = 31
        val PreampRange = -48.0..24.0
    }
}

data class EqualizerResponsePoint(val frequencyHz: Double, val gainDb: Double)

data class EqualizerResponse(
    val points: List<EqualizerResponsePoint>,
    val effectivePreampDb: Double,
    val peakGainDb: Double,
    val unsupportedBands: Int,
)

fun equalizerResponse(profile: EqualizerProfile, sampleRateHz: Int): EqualizerResponse {
    val plan = EqualizerPlan(profile, sampleRateHz)
    val points = responseFrequencies(20.0, minOf(20_000.0, sampleRateHz / 2.0), 300)
        .map { EqualizerResponsePoint(it, plan.filterGainDb(it) + plan.preampDb) }
    return EqualizerResponse(points, plan.preampDb, plan.peakDb + plan.preampDb, plan.unsupportedBands)
}

internal class EqualizerPlan(profile: EqualizerProfile, private val rate: Int) {
    private val active = if (profile.enabled) profile.selectedBands.filter {
        it.enabled && (!it.filter.usesGain || it.gainDb != 0.0)
    } else emptyList()
    private val digital = active.filter { it.frequencyHz < rate / 2.0 }
    val unsupportedBands = active.size - digital.size
    val coefficients = digital.map { Biquad.design(it, rate) }

    val peakDb: Double by lazy {
        val nyquist = rate / 2.0
        val centers = digital.map(EqualizerBand::frequencyHz)
        val grid = responseFrequencies(10.0, nyquist, 400)
        (centers + grid + 0.0).maxOf(::filterGainDb)
    }
    val preampDb = when {
        !profile.enabled -> 0.0
        profile.automaticHeadroom -> minOf(profile.preampDb, -peakDb.coerceAtLeast(0.0))
        else -> profile.preampDb
    }

    fun filterGainDb(hz: Double): Double {
        val angle = 2.0 * PI * hz / rate
        val real = cos(angle)
        val imaginary = sin(angle)
        val real2 = 2.0 * real * real - 1.0
        val imaginary2 = 2.0 * real * imaginary
        return coefficients.sumOf { it.gainDb(real, imaginary, real2, imaginary2) }
    }
}

private fun responseFrequencies(start: Double, end: Double, count: Int): List<Double> {
    val span = ln(end / start)
    return List(count + 1) { index -> start * exp(span * (index.toDouble() / count)) }
}

internal data class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    fun gainDb(real: Double, imaginary: Double, real2: Double, imaginary2: Double): Double {
        val numeratorReal = b0 + b1 * real + b2 * real2
        val numeratorImaginary = b1 * imaginary + b2 * imaginary2
        val denominatorReal = 1.0 + a1 * real + a2 * real2
        val denominatorImaginary = a1 * imaginary + a2 * imaginary2
        val power = (numeratorReal * numeratorReal + numeratorImaginary * numeratorImaginary) /
            (denominatorReal * denominatorReal + denominatorImaginary * denominatorImaginary)
        return 10.0 * log10(power.coerceAtLeast(1e-16))
    }

    companion object {
        // Bilinear-transform biquads with normalized a0. Shelf frequency is the gain midpoint.
        fun design(band: EqualizerBand, rate: Int): Biquad {
            val theta = 2.0 * PI * band.frequencyHz / rate
            val cosine = cos(theta)
            val alpha = sin(theta) / (2.0 * band.q)
            val minusTwiceCosine = -2.0 * cosine
            val denominator = 1.0 + alpha
            val a2 = 1.0 - alpha
            return when (band.filter) {
                EqualizerFilter.PEAKING -> {
                    val a = 10.0.pow(band.gainDb / 40.0)
                    normalized(1 + alpha * a, minusTwiceCosine, 1 - alpha * a, 1 + alpha / a, minusTwiceCosine, 1 - alpha / a)
                }
                EqualizerFilter.LOW_PASS -> {
                    val edge = 1.0 - cosine
                    normalized(edge / 2, edge, edge / 2, denominator, minusTwiceCosine, a2)
                }
                EqualizerFilter.HIGH_PASS -> {
                    val edge = 1.0 + cosine
                    normalized(edge / 2, -edge, edge / 2, denominator, minusTwiceCosine, a2)
                }
                EqualizerFilter.BAND_PASS -> normalized(alpha, 0.0, -alpha, denominator, minusTwiceCosine, a2)
                EqualizerFilter.NOTCH -> normalized(1.0, minusTwiceCosine, 1.0, denominator, minusTwiceCosine, a2)
                EqualizerFilter.ALL_PASS -> normalized(a2, minusTwiceCosine, denominator, denominator, minusTwiceCosine, a2)
                EqualizerFilter.LOW_SHELF, EqualizerFilter.HIGH_SHELF -> shelf(band, cosine, alpha)
            }
        }

        private fun shelf(band: EqualizerBand, cosine: Double, alpha: Double): Biquad {
            val amplitude = 10.0.pow(band.gainDb / 40.0)
            val plus = amplitude + 1.0
            val minus = amplitude - 1.0
            val edge = 2.0 * sqrt(amplitude) * alpha
            val low = band.filter == EqualizerFilter.LOW_SHELF
            val direction = if (low) 1.0 else -1.0
            val numerator = plus - direction * minus * cosine
            val denominator = plus + direction * minus * cosine
            return normalized(
                amplitude * (numerator + edge),
                2.0 * direction * amplitude * (minus - direction * plus * cosine),
                amplitude * (numerator - edge),
                denominator + edge,
                -2.0 * direction * (minus + direction * plus * cosine),
                denominator - edge,
            )
        }

        private fun normalized(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double): Biquad =
            Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }
}
