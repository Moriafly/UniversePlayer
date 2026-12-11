package com.moriafly.universeplayer.data.settings

import androidx.annotation.StringRes
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.lyrics.DEFAULT_LYRIC_SIZE
import com.moriafly.universeplayer.data.lyrics.LyricsDisplayPreferences
import com.moriafly.universeplayer.data.playback.PlaybackPreferences

internal const val WaveformProgressKey = "waveform_progress"
internal const val WaveformHeightKey = "waveform_height"
internal const val SpectrumStyleKey = "spectrum_style"
internal const val SpectrumColorKey = "spectrum_color"
internal const val AudioPreloadKey = "audio_preload_after_scan"

internal enum class SpectrumStyle(@StringRes val label: Int) {
    OFF(R.string.spectrum_off),
    BARS(R.string.spectrum_bars),
    LINE(R.string.spectrum_line),
    DOTS(R.string.spectrum_dots),
}

internal enum class SpectrumColor(@StringRes val label: Int) {
    WHITE(R.string.spectrum_color_white),
    ARTWORK(R.string.spectrum_color_artwork),
}

internal enum class WaveformHeight(@StringRes val label: Int, val scale: Float) {
    SHORT(R.string.waveform_height_short, 0.5f),
    MEDIUM(R.string.waveform_height_medium, 0.75f),
    TALL(R.string.waveform_height_tall, 1f),
}

internal enum class ThemeMode(@StringRes val label: Int) {
    SYSTEM(R.string.theme_system),
    LIGHT(R.string.theme_light),
    DARK(R.string.theme_dark),
}

internal enum class PlayerBackgroundMode(@StringRes val label: Int, val hasMotion: Boolean) {
    WHILE_PLAYING(R.string.player_background_while_playing, true),
    ALWAYS(R.string.player_background_always, true),
    STILL_ARTWORK(R.string.player_background_still, false),
    THEME(R.string.player_background_theme, false),
}

internal val playerBackgroundSpeeds = listOf(50, 75, 100, 150, 200)

internal enum class SongSort(@StringRes val label: Int) {
    TITLE(R.string.sort_title),
    ARTIST(R.string.sort_artist),
    ALBUM(R.string.sort_album),
    ADDED(R.string.sort_added),
    DURATION(R.string.sort_duration),
    RATING(R.string.song_rating),
}

internal data class LibraryPreferences(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val sort: SongSort = SongSort.TITLE,
    val descending: Boolean = false,
    val lyricSize: Int = DEFAULT_LYRIC_SIZE,
    val keepLyricsAwake: Boolean = false,
    val floatingLyrics: Boolean = false,
    val playback: PlaybackPreferences = PlaybackPreferences(),
    val lyricsDisplay: LyricsDisplayPreferences = LyricsDisplayPreferences(),
    val playerBackground: PlayerBackgroundMode = PlayerBackgroundMode.WHILE_PLAYING,
    val playerBackgroundSpeed: Int = 100,
    val waveformProgress: Boolean = false,
    val waveformHeight: WaveformHeight = WaveformHeight.TALL,
    val spectrumStyle: SpectrumStyle = SpectrumStyle.OFF,
    val spectrumColor: SpectrumColor = SpectrumColor.WHITE,
    val audioPreloadAfterScan: Boolean = false,
)
