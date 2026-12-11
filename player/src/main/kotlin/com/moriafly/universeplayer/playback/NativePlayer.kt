package com.moriafly.universeplayer.playback

import java.nio.ByteBuffer

internal object NativePlayer {
    const val DecoderFormatSize = 6

    init {
        System.loadLibrary("universe_player_core")
    }

    external fun openDecoder(
        fd: Int,
        cancelFd: Int,
        passthroughDsd: Boolean,
        startPositionMillis: Long,
        format: LongArray,
        outputSampleRateHz: Int = 0,
        outputChannels: Int = 0,
        tryIntegerPcm: Boolean = false,
    ): Long
    external fun readDecoder(handle: Long, buffer: ByteBuffer): Int
    external fun getDecoderTag(handle: Long, key: String): String?
    external fun getDecoderReplayGain(handle: Long, levels: DoubleArray)
    external fun closeDecoder(handle: Long)

    external fun openAudioAnalyzer(
        decoder: Long,
        rate: Int,
        channels: Int,
        fromDsd: Boolean,
        expectedFrames: Long,
        includeSpectrogram: Boolean,
    ): Long
    external fun measureAudioBlock(handle: Long, buffer: ByteBuffer, bytes: Int)
    external fun finishAudioAnalysis(handle: Long, levels: DoubleArray): Long
    external fun finishAudioSpectrogram(handle: Long, geometry: DoubleArray): ByteArray
    external fun audioWaveformPeaks(handle: Long): FloatArray
    external fun audioLoudnessBlocks(handle: Long): IntArray?
    external fun closeAudioAnalyzer(handle: Long)

    external fun openConvolver(impulse: FloatArray, impulseChannels: Int, channels: Int, sampleRateHz: Int, gain: Float): Long
    external fun processConvolver(handle: Long, buffer: ByteBuffer, offset: Int, bytes: Int, wetMix: Float): Boolean
    external fun closeConvolver(handle: Long)

    external fun stretchTempo(
        input: ByteBuffer,
        output: ByteBuffer,
        sampleRateHz: Int,
        channels: Int,
        initialSpeed: Double,
        steadyFrames: Int,
        rampFrames: Int,
    ): Int

    external fun usbPreflight(
        fd: Int,
        identity: IntArray,
        product: String,
        manufacturer: String,
        device: String,
        claimed: IntArray,
    ): IntArray

    external fun openUsb(
        fd: Int,
        identity: IntArray,
        product: String,
        manufacturer: String,
        device: String,
        configuration: Int,
        claimed: IntArray,
        unavailable: IntArray,
        sourceRate: Int,
        channels: Int,
        dop: Boolean,
        integerBits: Int,
        format: IntArray,
    ): Long

    external fun writeUsb(handle: Long, buffer: ByteBuffer, offset: Int, size: Int): Int
    external fun usbPcmStatus(handle: Long, reading: LongArray)
    external fun setUsbPlaying(handle: Long, playing: Boolean)
    external fun drainUsb(handle: Long): Boolean
    external fun closeUsb(handle: Long)
    external fun usbRetired(fd: Int): Boolean
}
