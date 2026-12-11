package com.moriafly.universeplayer.data.playback

import android.content.SharedPreferences
import com.moriafly.universeplayer.playback.PlaybackRate
import com.moriafly.universeplayer.playback.ReplayGainMode

internal fun SharedPreferences.readPlaybackPreferences(): PlaybackPreferences = PlaybackPreferences(
    skipUnavailable = getBoolean("skip_unavailable", false),
    localAutoplay = getBoolean("local_autoplay", false),
    restartOnPrevious = getBoolean("restart_on_previous", true),
    restorePosition = getBoolean("restore_position", true),
    resumeOnLaunch = getBoolean("resume_on_launch", false),
    allowConcurrentPlayback = getBoolean("allow_concurrent_playback", false),
    replayGain = ReplayGainMode.entries.find { it.name == getString("replay_gain", null) } ?: ReplayGainMode.OFF,
    transitionsEnabled = getBoolean("transitions_enabled", getBoolean("crossfade", false)),
    transitionStyle = TransitionStyle.entries.find { it.name == getString("transition_style", null) }
        ?: TransitionStyle.CROSSFADE,
    crossfadeSeconds = getInt("crossfade_seconds", 5).coerceIn(1, 12),
    gaplessPlayback = getBoolean("gapless_playback", true),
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
        .putString("replay_gain", preferences.replayGain.name)
        .putBoolean("transitions_enabled", preferences.transitionsEnabled)
        .putString("transition_style", preferences.transitionStyle.name)
        .putInt("crossfade_seconds", preferences.crossfadeSeconds)
        .putBoolean("gapless_playback", preferences.gaplessPlayback)
        .putPlaybackRate(preferences.rate)

internal const val PLAYBACK_SPEED_KEY = "playback_speed_percent"
internal const val PLAYBACK_PITCH_KEY = "playback_pitch_semitones"

internal fun SharedPreferences.readPlaybackRate(): PlaybackRate = PlaybackRate(
    speedPercent = getInt(PLAYBACK_SPEED_KEY, 100).coerceIn(PlaybackRate.SPEED_RANGE),
    pitchSemitones = getInt(PLAYBACK_PITCH_KEY, 0).coerceIn(PlaybackRate.PITCH_RANGE),
)

internal fun SharedPreferences.Editor.putPlaybackRate(rate: PlaybackRate): SharedPreferences.Editor =
    putInt(PLAYBACK_SPEED_KEY, rate.speedPercent).putInt(PLAYBACK_PITCH_KEY, rate.pitchSemitones)
