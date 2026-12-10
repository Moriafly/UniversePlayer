package com.moriafly.universeplayer.data.metadata

/**
 * ReplayGain 增益以 dB 计，峰值是相对满幅度的线性值
 * R128 增益保留原始 Q7.8 定点值，实际 dB 为原值除以 256
 * 存在标记使合法的零增益或静音峰值能和缺失标签区分
 */
internal data class ReplayGain(
    val hasGain: Boolean,
    val gainDb: Double,
    val hasPeak: Boolean,
    val peak: Double,
    val hasR128Gain: Boolean,
    val r128GainQ8: Int,
) {
    init {
        require(gainDb.isFinite() && (hasGain || gainDb == 0.0))
        require(peak.isFinite() && peak >= 0.0 && (hasPeak || peak == 0.0))
        require(hasR128Gain || r128GainQ8 == 0)
    }

    companion object {
        val Unknown = ReplayGain(
            hasGain = false,
            gainDb = 0.0,
            hasPeak = false,
            peak = 0.0,
            hasR128Gain = false,
            r128GainQ8 = 0,
        )
    }
}
