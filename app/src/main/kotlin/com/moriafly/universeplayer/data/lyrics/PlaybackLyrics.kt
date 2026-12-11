package com.moriafly.universeplayer.data.lyrics

import android.content.SharedPreferences
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import java.util.UUID

internal const val MAX_LYRIC_DELAY_MILLIS = 10_000L
internal const val LYRIC_DELAY_STEP_MILLIS = 100L

internal suspend fun playbackLyrics(
    preferences: SharedPreferences,
    library: MusicLibraryRepository,
    id: UUID,
): String {
    val track = library.getTrack(id) ?: return ""
    preferences.getString("lyrics.${track.id}", null)?.let { return it }
    for (previous in library.getPreviousTrackIds(track.id)) {
        preferences.getString("lyrics.$previous", null)?.let { return it }
    }
    return track.synchronizedLyrics.ifBlank { track.lyrics }
}

internal suspend fun playbackLyricDelay(
    preferences: SharedPreferences,
    library: MusicLibraryRepository,
    id: UUID,
): Long {
    val canonicalId = library.resolveTrackId(id)
    preferences.getLong("lyric_delay.$canonicalId", Long.MIN_VALUE).takeUnless { it == Long.MIN_VALUE }
        ?.let { return it }
    for (previous in library.getPreviousTrackIds(canonicalId)) {
        val delay = preferences.getLong("lyric_delay.$previous", Long.MIN_VALUE)
        if (delay != Long.MIN_VALUE) return delay
    }
    return 0
}
