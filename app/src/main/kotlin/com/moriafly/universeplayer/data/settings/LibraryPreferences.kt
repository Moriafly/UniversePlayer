package com.moriafly.universeplayer.data.settings

import androidx.annotation.StringRes
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.lyrics.DEFAULT_LYRIC_SIZE
import com.moriafly.universeplayer.data.lyrics.LyricsDisplayPreferences
import com.moriafly.universeplayer.data.playback.PlaybackPreferences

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
)
