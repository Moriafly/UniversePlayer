package com.moriafly.universeplayer.data.metadata

/**
 * 音频流的技术规格，采样率以 Hz 计，码率以 bit/s 计
 * 未知数值用 0 表示
 */
internal data class AudioFormat(
    val codecName: String,
    val codecProfile: String,
    val sampleFormat: String,
    val compression: AudioCompression,
    val sampleRateHz: Int,
    val channelCount: Int,
    val channelLayout: String,
    val bitsPerSample: Int,
    val bitRateBps: Long,
    val totalSamples: Long,
    val encoder: String,
) {
    init {
        require(sampleRateHz >= 0)
        require(channelCount >= 0)
        require(bitsPerSample >= 0)
        require(bitRateBps >= 0)
        require(totalSamples >= 0)
    }

    companion object {
        val Unknown = AudioFormat(
            codecName = "",
            codecProfile = "",
            sampleFormat = "",
            compression = AudioCompression.UNKNOWN,
            sampleRateHz = 0,
            channelCount = 0,
            channelLayout = "",
            bitsPerSample = 0,
            bitRateBps = 0,
            totalSamples = 0,
            encoder = "",
        )
    }
}
