package com.moriafly.universeplayer.ui.screen.lyricseditor

import com.moriafly.universeplayer.data.library.Song

internal sealed interface LyricsEditorState {
    data class Loading(val song: Song) : LyricsEditorState

    data class Ready(
        val song: Song,
        val savedSource: String,
        val source: String,
        val delayMillis: Long,
        val hasOverride: Boolean,
        val recoveredDraft: Boolean = false,
        val working: Boolean = false,
        val error: Int? = null,
    ) : LyricsEditorState {
        val dirty: Boolean get() = source != savedSource
    }
}
