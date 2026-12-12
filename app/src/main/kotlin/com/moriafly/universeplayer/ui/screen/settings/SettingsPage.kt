package com.moriafly.universeplayer.ui.screen.settings

import androidx.annotation.StringRes
import com.moriafly.universeplayer.R
import java.io.Serializable
import java.util.UUID

internal sealed interface SettingsPage : Serializable {
    @get:StringRes val title: Int
}

internal enum class Setting(override val title: Int) : SettingsPage {
    LIBRARY(R.string.library),
    APPEARANCE(R.string.theme),
    LYRICS(R.string.lyrics),
    PLAYBACK(R.string.playback_settings),

    IMPORT(R.string.import_audio),
    SORT(R.string.sort),
    SYNC_RESULTS(R.string.playlist_sync_results),

    THEME(R.string.theme_mode),
    BACKGROUND(R.string.player_background),
    BACKGROUND_SPEED(R.string.player_background_speed),
    WAVEFORM_HEIGHT(R.string.waveform_height),
    SPECTRUM_STYLE(R.string.spectrum_style),
    SPECTRUM_COLOR(R.string.spectrum_color),

    LYRIC_SIZE(R.string.lyric_size),
    COMPANION_SIZE(R.string.lyrics_companion_size),
    OVERLAY_SIZE(R.string.lyrics_overlay_size),

    PLAYBACK_BEHAVIOR(R.string.playback_behavior),
    PLAYBACK_RATE(R.string.playback_rate),
    DSD_OUTPUT(R.string.dsd_output),
    REPLAY_GAIN(R.string.replay_gain),
    CROSSFEED(R.string.crossfeed),
    SLEEP_TIMER(R.string.sleep_timer),
    TRANSITION_STYLE(R.string.transition_style),
    CROSSFADE_DURATION(R.string.crossfade_duration),
}

internal enum class EqualizerPage(override val title: Int) : SettingsPage {
    CONTROLS(R.string.equalizer),
    MODE(R.string.eq_mode),
    PRESETS(R.string.eq_presets),
    RESPONSE(R.string.eq_response),
    EXPORT(R.string.eq_export),
    CONVOLUTION(R.string.convolution_reverb),
    DYNAMICS(R.string.eq_dynamics),
}

internal sealed interface QueuePage : SettingsPage {
    data object Queues : QueuePage {
        override val title get() = R.string.playback_queues
    }

    data class Preview(val id: UUID?) : QueuePage {
        override val title get() = R.string.queue_preview
    }
}
