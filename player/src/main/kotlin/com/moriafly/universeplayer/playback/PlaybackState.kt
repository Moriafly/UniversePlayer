package com.moriafly.universeplayer.playback

enum class DsdOutput {
    D2P,
    DOP,
    NATIVE,
}

sealed interface PlaybackFormat {
    val channels: Int

    data class Pcm(
        val sampleRateHz: Int,
        override val channels: Int,
        val fromDsd: Boolean,
    ) : PlaybackFormat

    data class UsbPcm(
        val sampleRateHz: Int,
        override val channels: Int,
        val sourceBits: Int,
        val wireBits: Int,
    ) : PlaybackFormat

    data class Dop(
        val carrierSampleRateHz: Int,
        override val channels: Int,
    ) : PlaybackFormat

    data class NativeDsd(
        val dsdBitRate: Int,
        override val channels: Int,
    ) : PlaybackFormat
}

enum class PlaybackPhase {
    EMPTY,
    READY,
    PREPARING,
    PLAYING,
    PAUSED,
    ENDED,
    FAILED,
    WAITING_FOR_AUDIO_FOCUS,
}

enum class PlaybackFailure {
    SOURCE,
    SYSTEM_OUTPUT,
    AUDIO_FOCUS,
    USB_MISSING,
    USB_MULTIPLE,
    USB_PERMISSION,
    USB_FORMAT,
    USB_STREAM,
    USB_DISCONNECTED,
}

enum class PlaybackMix { CROSSFADE, SMART, TEMPO_MATCH }

data class PlaybackState(
    val phase: PlaybackPhase,
    val dsdOutput: DsdOutput,
    val format: PlaybackFormat? = null,
    val failure: PlaybackFailure? = null,
    val positionMillis: Long = 0,
    val durationMillis: Long = 0,
    val mix: PlaybackMix? = null,
    val playbackSpeed: Float = 1f,
    val rateAdjustmentRejected: Boolean = false,
    /** Elapsed audio output time across sources, independent of position changes and playback speed. */
    val renderedAudioMillis: Long = 0,
    val usbPcmVerified: Boolean = false,
    /** Monotonic System.nanoTime() of the position sample while playing. */
    val positionSampleNanos: Long = 0,
) {
    val supportsRateAdjustment: Boolean get() = format == null || format is PlaybackFormat.Pcm

    val canPause: Boolean
        get() = phase == PlaybackPhase.PLAYING || phase == PlaybackPhase.PREPARING ||
            phase == PlaybackPhase.WAITING_FOR_AUDIO_FOCUS
}
