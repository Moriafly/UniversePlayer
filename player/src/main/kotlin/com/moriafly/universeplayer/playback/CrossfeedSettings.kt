package com.moriafly.universeplayer.playback

enum class CrossfeedPreset(internal val tuning: CrossfeedTuning?) {
    OFF(null),
    GENTLE(CrossfeedTuning(500.0, 689.0, -9.0, -1.8)),
    DEFAULT(CrossfeedTuning(500.0, 711.0, -6.75, -2.25)),
    STRONG(CrossfeedTuning(700.0, 1_021.0, -5.5, -2.5)),
}

data class CrossfeedSettings(
    val preset: CrossfeedPreset = CrossfeedPreset.OFF,
    val mixPercent: Int = 100,
) {
    init {
        require(mixPercent in 0..100)
    }

    internal val enabled = preset.tuning != null && mixPercent > 0
}

internal data class CrossfeedTuning(
    val farEarCutoffHz: Double,
    val nearEarShelfHz: Double,
    val farEarLevelDb: Double,
    val nearEarBassDb: Double,
)
