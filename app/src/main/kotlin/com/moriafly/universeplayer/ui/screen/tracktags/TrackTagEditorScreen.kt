package com.moriafly.universeplayer.ui.screen.tracktags

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.CoverEdit
import com.moriafly.universeplayer.data.library.EditableTag
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.sheetContentPadding
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdge
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.GlasmioTextField

@Composable
internal fun TrackTagEditorScreen(
    state: TagEditorUiState,
    onChange: (EditableTag, String) -> Unit,
    onCover: (CoverEdit) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val documents = LocalPlayerDocuments.current
    val label = stringResource(R.string.edit_tags)
    val ready = state as? TagEditorUiState.Ready
    val saving = ready?.saving == true
    val listState = rememberLazyListState()
    GlasmioBottomSheet(
        title = label,
        onDismissRequest = onDismiss,
        skipPartiallyExpanded = true,
        dismissOnBackPress = !saving,
        dismissOnClickOutside = !saving,
        topBarBlurProgress = rememberGlasmioHeaderScrollEdge(listState),
        topBar = {
            GlasmioSheetTopToolbar(
                title = label,
                navigation = { PlayerIcon(R.drawable.ic_down, R.string.close, onDismiss, enabled = !saving) },
                actions = {
                    if (saving) GlasmioProgressIndicator(size = 22.dp)
                    else GlasmioButton(onSave, enabled = ready?.hasChanges == true) {
                        PlayerText(stringResource(R.string.save))
                    }
                },
            )
        },
    ) {
        LazyColumn(
            state = listState,
            contentPadding = sheetContentPadding(horizontal = 20.dp),
        ) {
            if (ready == null) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        GlasmioProgressIndicator()
                    }
                }
            } else {
                ready.error?.let { error ->
                    item {
                        PlayerText(
                            stringResource(error),
                            modifier = Modifier.padding(bottom = 12.dp),
                            color = GlasmioTheme.colors.destructive,
                        )
                    }
                }
                item {
                    GlasmioSectionTitle(stringResource(R.string.tag_cover))
                    GlasmioGroupedList {
                        GlasmioListRow(
                            title = stringResource(R.string.tag_choose_cover),
                            leading = {
                                if (ready.cover == CoverEdit.Keep) Cover(ready.song, Modifier.size(38.dp), radius = 6.dp)
                            },
                            detail = if (ready.cover is CoverEdit.Replace) stringResource(R.string.tag_cover_selected) else null,
                            enabled = !saving,
                            onClick = documents::chooseTagCover,
                        )
                        GlasmioListRow(
                            title = stringResource(R.string.tag_remove_cover),
                            enabled = !saving && ready.cover != CoverEdit.Remove,
                            onClick = { onCover(CoverEdit.Remove) },
                        )
                        if (ready.cover != CoverEdit.Keep) {
                            GlasmioListRow(
                                title = stringResource(R.string.tag_keep_cover),
                                enabled = !saving,
                                onClick = { onCover(CoverEdit.Keep) },
                            )
                        }
                    }
                }

                items(EditableTag.entries) { field ->
                    val title = stringResource(field.label)
                    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        GlasmioSectionTitle(title)
                        GlasmioTextField(
                            value = ready.fields[field].orEmpty(),
                            onValueChange = { onChange(field, it) },
                            placeholder = title,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !saving,
                        )
                    }
                }
            }
        }
    }
}

private val EditableTag.label: Int get() = when (this) {
    EditableTag.TITLE -> R.string.sort_title
    EditableTag.ARTIST -> R.string.sort_artist
    EditableTag.ALBUM -> R.string.sort_album
    EditableTag.ALBUM_ARTIST -> R.string.tag_album_artist
    EditableTag.GENRE -> R.string.tag_genre
    EditableTag.DATE -> R.string.tag_date
}
