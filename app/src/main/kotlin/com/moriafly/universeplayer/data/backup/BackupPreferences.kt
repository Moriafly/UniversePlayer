package com.moriafly.universeplayer.data.backup

import android.content.SharedPreferences
import com.moriafly.universeplayer.data.equalizer.EqualizerPresetsKey
import com.moriafly.universeplayer.data.equalizer.EqualizerProfileKey
import com.moriafly.universeplayer.data.playback.CROSSFEED_MIX_KEY
import com.moriafly.universeplayer.data.playback.CROSSFEED_PRESET_KEY
import com.moriafly.universeplayer.data.playback.PAUSE_ON_BLUETOOTH_AUDIO_CONNECT_KEY
import com.moriafly.universeplayer.data.playback.PAUSE_ON_USB_AUDIO_CONNECT_KEY
import com.moriafly.universeplayer.data.playback.PLAYBACK_PITCH_KEY
import com.moriafly.universeplayer.data.playback.PLAYBACK_SPEED_KEY
import com.moriafly.universeplayer.data.playback.PREFER_USB_PCM_KEY
import com.moriafly.universeplayer.data.playback.REPLAY_GAIN_PREAMP_KEY
import com.moriafly.universeplayer.data.playback.REPLAY_GAIN_PREVENT_CLIPPING_KEY
import com.moriafly.universeplayer.data.settings.AudioPreloadKey
import com.moriafly.universeplayer.data.settings.SpectrumColorKey
import com.moriafly.universeplayer.data.settings.SpectrumStyleKey
import com.moriafly.universeplayer.data.settings.WaveformHeightKey
import com.moriafly.universeplayer.data.settings.WaveformProgressKey
import org.json.JSONArray
import org.json.JSONObject

internal object BackupPreferences {
    private val libraryBooleans = setOf(
        "descending", "scan_device", "migrated_recent", "playlist_sync_automatic", "keep_lyrics_awake",
        "lyrics_overlay", "lyrics_translations", "lyrics_pronunciation", "lyrics_highlight_words",
        "lyrics_overlay_translations", "lyrics_overlay_next_line", "skip_unavailable", "restart_on_previous",
        "restore_position", "resume_on_launch", "allow_concurrent_playback", "transitions_enabled",
        "crossfade", "gapless_playback", "local_autoplay",
        PAUSE_ON_USB_AUDIO_CONNECT_KEY, PAUSE_ON_BLUETOOTH_AUDIO_CONNECT_KEY,
        PREFER_USB_PCM_KEY,
        REPLAY_GAIN_PREVENT_CLIPPING_KEY,
        WaveformProgressKey,
        AudioPreloadKey,
    )
    private val libraryIntegers = setOf(
        "player_background_speed", "lyric_size", "lyrics_companion_size", "lyrics_overlay_size",
        "crossfade_seconds", PLAYBACK_SPEED_KEY, PLAYBACK_PITCH_KEY,
        CROSSFEED_MIX_KEY,
        REPLAY_GAIN_PREAMP_KEY,
    )
    private val libraryStrings = setOf(
        "theme", "sort", "player_background", "playlist_sync_tree", "playlist_sync_folder_name",
        "replay_gain", "transition_style",
        CROSSFEED_PRESET_KEY,
        WaveformHeightKey, SpectrumStyleKey, SpectrumColorKey,
    )
    private val playbackStrings = setOf(
        "dsd", "equalizer", "queue", "named_queues", "active_named_queue", "inactive_session_queue",
        EqualizerProfileKey, EqualizerPresetsKey,
    )

    fun export(preferences: SharedPreferences, playback: Boolean): JSONObject = JSONObject().apply {
        for ((key, value) in preferences.all) {
            if (type(key, playback) == null) continue
            put(key, if (value is Set<*>) JSONArray(value.toList()) else value)
        }
    }

    fun restore(settings: JSONObject, editor: SharedPreferences.Editor, playback: Boolean) {
        for (key in settings.keys()) {
            when (type(key, playback)) {
                "boolean" -> editor.putBoolean(key, settings.get(key) as Boolean)
                "int" -> editor.putInt(key, (settings.get(key) as Number).toInt())
                "long" -> editor.putLong(key, (settings.get(key) as Number).toLong())
                "string" -> editor.putString(key, settings.get(key) as String)
                "set" -> {
                    val array = settings.getJSONArray(key)
                    editor.putStringSet(key, (0 until array.length()).mapTo(mutableSetOf()) { array.get(it) as String })
                }
            }
        }
    }

    private fun type(key: String, playback: Boolean): String? = if (playback) {
        when {
            key in playbackStrings || key.startsWith("inactive_named_queue.") -> "string"
            key == "progress_playing" -> "boolean"
            key == "progress_entry" || key == "progress_position" -> "long"
            else -> null
        }
    } else {
        when {
            key in libraryBooleans -> "boolean"
            key in libraryIntegers -> "int"
            key in libraryStrings || key.startsWith("lyrics.") -> "string"
            key.startsWith("lyric_delay.") -> "long"
            key == "folders" -> "set"
            else -> null
        }
    }
}
