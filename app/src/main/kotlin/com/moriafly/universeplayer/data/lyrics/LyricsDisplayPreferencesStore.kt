package com.moriafly.universeplayer.data.lyrics

import android.content.SharedPreferences

internal fun SharedPreferences.readLyricsDisplayPreferences(): LyricsDisplayPreferences =
    LyricsDisplayPreferences(
        translations = getBoolean("lyrics_translations", true),
        pronunciation = getBoolean("lyrics_pronunciation", true),
        highlightWords = getBoolean("lyrics_highlight_words", true),
        companionSize = getInt("lyrics_companion_size", DEFAULT_LYRIC_COMPANION_SIZE).coerceIn(12, 26),
        floatingTranslations = getBoolean("lyrics_overlay_translations", true),
        floatingNextLine = getBoolean("lyrics_overlay_next_line", false),
        floatingSize = getInt("lyrics_overlay_size", 16).coerceIn(12, 28),
    )

internal fun SharedPreferences.Editor.putLyricsDisplayPreferences(
    preferences: LyricsDisplayPreferences,
): SharedPreferences.Editor = putBoolean("lyrics_translations", preferences.translations)
    .putBoolean("lyrics_pronunciation", preferences.pronunciation)
    .putBoolean("lyrics_highlight_words", preferences.highlightWords)
    .putInt("lyrics_companion_size", preferences.companionSize)
    .putBoolean("lyrics_overlay_translations", preferences.floatingTranslations)
    .putBoolean("lyrics_overlay_next_line", preferences.floatingNextLine)
    .putInt("lyrics_overlay_size", preferences.floatingSize)
