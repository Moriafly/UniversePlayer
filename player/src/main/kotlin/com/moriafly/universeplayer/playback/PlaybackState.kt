package com.moriafly.universeplayer.playback

enum class DsdOutput {
    D2P,
    DOP,
    NATIVE,
}

enum class PlaybackEncoding {
    PCM,
    D2P,
    DOP,
    NATIVE_DSD,
}

data class PlaybackFormat(
    val encoding: PlaybackEncoding,
    val sourceDsdBitRate: Int,
    val outputRate: Int,
    val channels: Int,
)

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
    val format: PlaybackFormat? = null,
    val failure: PlaybackFailure? = null,
)
