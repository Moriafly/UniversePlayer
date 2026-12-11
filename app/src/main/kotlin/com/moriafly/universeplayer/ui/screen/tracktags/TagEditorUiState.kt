package com.moriafly.universeplayer.ui.screen.tracktags

import android.content.IntentSender
import android.net.Uri
import androidx.annotation.StringRes
import com.moriafly.universeplayer.data.library.CoverEdit
import com.moriafly.universeplayer.data.library.EditableTag
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.library.TagChanges

internal sealed interface TagEditorUiState {
    data class Loading(val song: Song) : TagEditorUiState

    data class Ready(
        val song: Song,
        val extension: String,
        val originalFields: Map<EditableTag, String>,
        val fields: Map<EditableTag, String> = originalFields,
        val cover: CoverEdit = CoverEdit.Keep,
        val saving: Boolean = false,
        @StringRes val error: Int? = null,
    ) : TagEditorUiState {
        val hasChanges: Boolean get() = fields != originalFields || cover != CoverEdit.Keep

        fun changes() = TagChanges(
            fields.filter { (tag, value) -> value != originalFields[tag] }.mapValues { it.value.trim() },
            cover,
        )
    }
}

internal sealed interface TagAccessRequest {
    data class Media(val sender: IntentSender) : TagAccessRequest
    data class Document(val originalUri: Uri) : TagAccessRequest
}
