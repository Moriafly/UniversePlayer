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

data class PlaybackState(
    val phase: PlaybackPhase,
    val dsdOutput: DsdOutput,
    val format: PlaybackFormat? = null,
    val failure: PlaybackFailure? = null,
)
