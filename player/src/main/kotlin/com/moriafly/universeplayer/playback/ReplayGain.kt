package com.moriafly.universeplayer.playback

import kotlin.math.pow

enum class ReplayGainMode { OFF, TRACK, ALBUM }

data class ReplayGainSettings(
    val mode: ReplayGainMode = ReplayGainMode.OFF,
    val preampDb: Int = 0,
    val preventClipping: Boolean = true,
) {
    init {
        require(preampDb in PreampRange)
    }

    internal val preampAmplitude = 10.0.pow(preampDb / 20.0)

    companion object {
        val PreampRange = -12..12
    }
}

data class ReplayGainAdjustment(val gainDb: Double, val peak: Double? = null) {
    init {
        require(gainDb.isFinite())
        require(peak == null || peak.isFinite() && peak > 0.0)
    }

    private val gainAmplitude = 10.0.pow(gainDb.coerceIn(-128.0, 128.0) / 20.0)

    internal fun amplitude(settings: ReplayGainSettings, measuredPeak: Double?): Double {
        val linear = gainAmplitude * settings.preampAmplitude
        val limit = peak ?: measuredPeak
        return if (settings.preventClipping && limit != null) minOf(linear, 1.0 / limit) else linear
    }
}

data class MeasuredReplayGain(
    val track: ReplayGainAdjustment? = null,
    val album: ReplayGainAdjustment? = null,
)

data class EmbeddedReplayGain(val track: ReplayGainAdjustment?, val album: ReplayGainAdjustment?)

internal data class ReplayGainLevels(
    val track: ReplayGainAdjustment? = null,
    val album: ReplayGainAdjustment? = track,
) {
    fun amplitude(mode: ReplayGainMode): Double = amplitude(ReplayGainSettings(mode))

    fun amplitude(
        settings: ReplayGainSettings,
        measured: MeasuredReplayGain? = null,
        preferMeasuredTrack: Boolean = false,
    ): Double {
        val measuredTrack = measured?.track
        val measuredAlbum = measured?.album
        val selectedTrack = if (preferMeasuredTrack) measuredTrack ?: track else track ?: measuredTrack
        return when (settings.mode) {
            ReplayGainMode.OFF -> 1.0
            ReplayGainMode.TRACK -> selectedTrack?.amplitude(settings, measuredTrack?.peak)
                ?: (album ?: measuredAlbum)?.amplitude(settings, measuredAlbum?.peak) ?: 1.0
            ReplayGainMode.ALBUM -> (album ?: measuredAlbum)?.amplitude(settings, measuredAlbum?.peak)
                ?: selectedTrack?.amplitude(settings, measuredTrack?.peak) ?: 1.0
        }
    }

    companion object {
        fun read(
            tag: (String) -> String?,
            native: DoubleArray,
        ): ReplayGainLevels {
            fun readAdjustment(scope: String, gainIndex: Int, peakIndex: Int): ReplayGainAdjustment? {
                val gain = tag("replaygain_${scope}_gain").gainDb()
                    // R128's reference is 5 dB below the revised ReplayGain reference.
                    ?: tag("r128_${scope}_gain")?.trim()?.toShortOrNull()?.let { it / 256.0 + 5.0 }
                    ?: native[gainIndex].takeIf(Double::isFinite)
                    ?: return null
                val peak = tag("replaygain_${scope}_peak")?.trim()?.toDoubleOrNull()?.validPeak()
                    ?: native[peakIndex].validPeak()
                return ReplayGainAdjustment(gain, peak)
            }

            return ReplayGainLevels(
                track = readAdjustment("track", 0, 1),
                album = readAdjustment("album", 2, 3),
            )
        }

        private fun String?.gainDb(): Double? = this?.trim()?.let { value ->
            val number = if (value.endsWith("dB", ignoreCase = true)) value.dropLast(2).trimEnd() else value
            number.toDoubleOrNull()?.takeIf(Double::isFinite)
        }

        private fun Double.validPeak(): Double? = takeIf { it.isFinite() && it > 0 }
    }
}
