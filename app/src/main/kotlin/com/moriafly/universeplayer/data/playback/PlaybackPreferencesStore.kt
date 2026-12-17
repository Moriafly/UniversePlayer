package com.moriafly.universeplayer.data.playback

import android.content.SharedPreferences
import com.moriafly.universeplayer.playback.CrossfeedPreset
import com.moriafly.universeplayer.playback.CrossfeedSettings
import com.moriafly.universeplayer.playback.PlaybackRate
import com.moriafly.universeplayer.playback.ReplayGainMode
import com.moriafly.universeplayer.playback.ReplayGainSettings

internal fun SharedPreferences.readPlaybackPreferences(): PlaybackPreferences = PlaybackPreferences(
    skipUnavailable = getBoolean("skip_unavailable", false),
    localAutoplay = getBoolean("local_autoplay", false),
    restartOnPrevious = getBoolean("restart_on_previous", true),
    restorePosition = getBoolean("restore_position", true),
    resumeOnLaunch = getBoolean("resume_on_launch", false),
    allowConcurrentPlayback = getBoolean("allow_concurrent_playback", false),
    pauseOnUsbAudioConnect = getBoolean(PAUSE_ON_USB_AUDIO_CONNECT_KEY, false),
    pauseOnBluetoothAudioConnect = getBoolean(PAUSE_ON_BLUETOOTH_AUDIO_CONNECT_KEY, false),
    preferUsbPcm = getBoolean(PREFER_USB_PCM_KEY, false),
    replayGain = ReplayGainSettings(
        mode = ReplayGainMode.entries.find { it.name == getString("replay_gain", null) } ?: ReplayGainMode.OFF,
        preampDb = getInt(REPLAY_GAIN_PREAMP_KEY, 0).coerceIn(ReplayGainSettings.PreampRange),
        preventClipping = getBoolean(REPLAY_GAIN_PREVENT_CLIPPING_KEY, true),
    ),
    crossfeed = CrossfeedSettings(
        preset = CrossfeedPreset.entries.find { it.name == getString(CROSSFEED_PRESET_KEY, null) } ?: CrossfeedPreset.OFF,
        mixPercent = getInt(CROSSFEED_MIX_KEY, 100).coerceIn(0, 100),
    ),
    transitionsEnabled = getBoolean("transitions_enabled", getBoolean("crossfade", false)),
    transitionStyle = TransitionStyle.entries.find { it.name == getString("transition_style", null) }
        ?: TransitionStyle.CROSSFADE,
    crossfadeSeconds = getInt("crossfade_seconds", 5).coerceIn(1, 12),
    gaplessPlayback = getBoolean("gapless_playback", true),
    animatedArtwork = getBoolean("animated_artwork", false),
    artworkLoopPause = getBoolean("artwork_loop_pause", true),
    artworkSpeed = getFloat("artwork_speed", 1f).takeIf { it in artworkSpeeds } ?: 1f,
    artworkNames = getString("artwork_names", null) ?: DefaultArtworkNames,
    rate = readPlaybackRate(),
)

internal fun SharedPreferences.Editor.putPlaybackPreferences(
    preferences: PlaybackPreferences,
): SharedPreferences.Editor =
    putBoolean("skip_unavailable", preferences.skipUnavailable)
        .putBoolean("local_autoplay", preferences.localAutoplay)
        .putBoolean("restart_on_previous", preferences.restartOnPrevious)
        .putBoolean("restore_position", preferences.restorePosition)
        .putBoolean("resume_on_launch", preferences.resumeOnLaunch)
        .putBoolean("allow_concurrent_playback", preferences.allowConcurrentPlayback)
        .putBoolean(PAUSE_ON_USB_AUDIO_CONNECT_KEY, preferences.pauseOnUsbAudioConnect)
        .putBoolean(PAUSE_ON_BLUETOOTH_AUDIO_CONNECT_KEY, preferences.pauseOnBluetoothAudioConnect)
        .putBoolean(PREFER_USB_PCM_KEY, preferences.preferUsbPcm)
        .putString("replay_gain", preferences.replayGain.mode.name)
        .putInt(REPLAY_GAIN_PREAMP_KEY, preferences.replayGain.preampDb)
        .putBoolean(REPLAY_GAIN_PREVENT_CLIPPING_KEY, preferences.replayGain.preventClipping)
        .putCrossfeedSettings(preferences.crossfeed)
        .putBoolean("transitions_enabled", preferences.transitionsEnabled)
        .putString("transition_style", preferences.transitionStyle.name)
        .putInt("crossfade_seconds", preferences.crossfadeSeconds)
        .putBoolean("gapless_playback", preferences.gaplessPlayback)
        .putBoolean("animated_artwork", preferences.animatedArtwork)
        .putBoolean("artwork_loop_pause", preferences.artworkLoopPause)
        .putFloat("artwork_speed", preferences.artworkSpeed)
        .putString("artwork_names", preferences.artworkNames)
        .putPlaybackRate(preferences.rate)

internal const val PLAYBACK_SPEED_KEY = "playback_speed_percent"
internal const val PLAYBACK_PITCH_KEY = "playback_pitch_semitones"
internal const val REPLAY_GAIN_PREAMP_KEY = "replay_gain_preamp_db"
internal const val REPLAY_GAIN_PREVENT_CLIPPING_KEY = "replay_gain_prevent_clipping"
internal const val CROSSFEED_PRESET_KEY = "crossfeed_preset"
internal const val CROSSFEED_MIX_KEY = "crossfeed_mix_percent"
internal const val PAUSE_ON_USB_AUDIO_CONNECT_KEY = "pause_on_usb_audio_connect"
internal const val PAUSE_ON_BLUETOOTH_AUDIO_CONNECT_KEY = "pause_on_bluetooth_audio_connect"
internal const val PREFER_USB_PCM_KEY = "prefer_usb_pcm"

internal fun SharedPreferences.readPlaybackRate(): PlaybackRate = PlaybackRate(
    speedPercent = getInt(PLAYBACK_SPEED_KEY, 100).coerceIn(PlaybackRate.SPEED_RANGE),
    pitchSemitones = getInt(PLAYBACK_PITCH_KEY, 0).coerceIn(PlaybackRate.PITCH_RANGE),
)

internal fun SharedPreferences.Editor.putPlaybackRate(rate: PlaybackRate): SharedPreferences.Editor =
    putInt(PLAYBACK_SPEED_KEY, rate.speedPercent).putInt(PLAYBACK_PITCH_KEY, rate.pitchSemitones)

internal fun SharedPreferences.Editor.putCrossfeedSettings(settings: CrossfeedSettings): SharedPreferences.Editor =
    putString(CROSSFEED_PRESET_KEY, settings.preset.name).putInt(CROSSFEED_MIX_KEY, settings.mixPercent)
