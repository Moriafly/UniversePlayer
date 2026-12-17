package com.moriafly.universeplayer.data.playback

import androidx.annotation.StringRes
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.playback.CrossfeedSettings
import com.moriafly.universeplayer.playback.PlaybackRate
import com.moriafly.universeplayer.playback.ReplayGainSettings

internal enum class TransitionStyle(@StringRes val label: Int) {
    CROSSFADE(R.string.crossfade),
    SMART_MIX(R.string.smart_mix),
}

internal data class PlaybackPreferences(
    val skipUnavailable: Boolean = false,
    val localAutoplay: Boolean = false,
    val restartOnPrevious: Boolean = true,
    val restorePosition: Boolean = true,
    val resumeOnLaunch: Boolean = false,
    val allowConcurrentPlayback: Boolean = false,
    val pauseOnUsbAudioConnect: Boolean = false,
    val pauseOnBluetoothAudioConnect: Boolean = false,
    val preferUsbPcm: Boolean = false,
    val replayGain: ReplayGainSettings = ReplayGainSettings(),
    val crossfeed: CrossfeedSettings = CrossfeedSettings(),
    val transitionsEnabled: Boolean = false,
    val transitionStyle: TransitionStyle = TransitionStyle.CROSSFADE,
    val crossfadeSeconds: Int = 5,
    val gaplessPlayback: Boolean = true,
    val animatedArtwork: Boolean = false,
    val artworkLoopPause: Boolean = true,
    val artworkSpeed: Float = 1f,
    val artworkNames: String = DefaultArtworkNames,
    val rate: PlaybackRate = PlaybackRate(),
)

internal const val DefaultArtworkNames = "cover.mp4\nfolder.mp4\nalbum.mp4\nartwork.mp4\nanimated.mp4"

internal val artworkSpeeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
