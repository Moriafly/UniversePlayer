package com.moriafly.universeplayer.data.lyrics

import com.moriafly.universeplayer.lyrics.LyricCompanionKind

internal const val DEFAULT_LYRIC_SIZE = 28
internal const val DEFAULT_LYRIC_COMPANION_SIZE = 18

internal data class LyricsDisplayPreferences(
    val translations: Boolean = true,
    val pronunciation: Boolean = true,
    val highlightWords: Boolean = true,
    val companionSize: Int = DEFAULT_LYRIC_COMPANION_SIZE,
    val floatingTranslations: Boolean = true,
    val floatingNextLine: Boolean = false,
    val floatingSize: Int = 16,
) {
    fun shows(kind: LyricCompanionKind): Boolean = when (kind) {
        LyricCompanionKind.TRANSLATION -> translations
        LyricCompanionKind.PRONUNCIATION -> pronunciation
        LyricCompanionKind.BACKGROUND -> true
    }
}
