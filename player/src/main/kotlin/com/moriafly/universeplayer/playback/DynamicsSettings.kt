package com.moriafly.universeplayer.playback

data class CompressorSettings(
    val enabled: Boolean = false,
    val thresholdDb: Double = -18.0,
    val ratio: Double = 3.0,
    val attackMillis: Double = 12.0,
    val releaseMillis: Double = 140.0,
    val makeupGainDb: Double = 0.0,
    val kneeDb: Double = 0.0,
) {
    init {
        require(thresholdDb in ThresholdRange && ratio in RatioRange && attackMillis in AttackRange)
        require(releaseMillis in ReleaseRange && makeupGainDb in MakeupGainRange && kneeDb in KneeRange)
    }

    companion object {
        val ThresholdRange = -60.0..0.0
        val RatioRange = 1.0..20.0
        val AttackRange = 1.0..100.0
        val ReleaseRange = 20.0..500.0
        val MakeupGainRange = -12.0..12.0
        val KneeRange = 0.0..18.0
    }
}

data class PeakLimiterSettings(
    val enabled: Boolean = false,
    val inputGainDb: Double = 0.0,
    val ceilingDb: Double = -0.3,
    val releaseMillis: Double = 80.0,
) {
    init {
        require(inputGainDb in InputGainRange && ceilingDb in CeilingRange && releaseMillis in ReleaseRange)
    }

    companion object {
        val InputGainRange = 0.0..12.0
        val CeilingRange = -12.0..0.0
        val ReleaseRange = 20.0..300.0
    }
}
