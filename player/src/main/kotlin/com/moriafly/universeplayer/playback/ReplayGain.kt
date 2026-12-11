package com.moriafly.universeplayer.playback

import kotlin.math.pow

enum class ReplayGainMode { OFF, TRACK, ALBUM }

internal data class ReplayGainLevels(
    private val track: Double = 1.0,
    private val album: Double = track,
) {
    fun amplitude(mode: ReplayGainMode): Double = when (mode) {
        ReplayGainMode.OFF -> 1.0
        ReplayGainMode.TRACK -> track
        ReplayGainMode.ALBUM -> album
    }

    companion object {
        fun read(tag: (String) -> String?, native: DoubleArray): ReplayGainLevels {
            fun readAmplitude(scope: String, gainIndex: Int, peakIndex: Int): Double? {
                val gain = tag("replaygain_${scope}_gain").gainDb()
                    // R128's reference is 5 dB below the revised ReplayGain reference.
                    ?: tag("r128_${scope}_gain")?.trim()?.toShortOrNull()?.let { it / 256.0 + 5.0 }
                    ?: native[gainIndex].takeIf(Double::isFinite)
                    ?: return null
                val peak = tag("replaygain_${scope}_peak")?.trim()?.toDoubleOrNull()?.validPeak()
                    ?: native[peakIndex].validPeak()
                val amplitude = 10.0.pow(gain.coerceIn(-128.0, 128.0) / 20.0)
                return if (peak != null) minOf(amplitude, 1.0 / peak) else amplitude
            }

            val track = readAmplitude("track", 0, 1)
            val album = readAmplitude("album", 2, 3)
            return ReplayGainLevels(track = track ?: album ?: 1.0, album = album ?: track ?: 1.0)
        }

        private fun String?.gainDb(): Double? = this?.trim()?.let { value ->
            val number = if (value.endsWith("dB", ignoreCase = true)) value.dropLast(2).trimEnd() else value
            number.toDoubleOrNull()?.takeIf(Double::isFinite)
        }

        private fun Double.validPeak(): Double? = takeIf { it.isFinite() && it > 0 }
    }
}
