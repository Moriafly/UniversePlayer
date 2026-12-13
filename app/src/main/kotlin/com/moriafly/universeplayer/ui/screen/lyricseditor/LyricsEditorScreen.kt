package com.moriafly.universeplayer.ui.screen.lyricseditor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.lyrics.LYRIC_DELAY_STEP_MILLIS
import com.moriafly.universeplayer.lyrics.LyricSyncDocument
import com.moriafly.universeplayer.lyrics.LyricSyncRow
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.formatLrcTime
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.OptionsMenu
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioEditableText
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl

private enum class LyricsEditorPage { SOURCE, SYNC }

private enum class LyricsEditorConfirmation(val title: Int, val message: Int) {
    DISCARD(R.string.discard_lyrics_draft, R.string.lyrics_discard_prompt),
    RESTORE(R.string.restore_original_lyrics, R.string.lyrics_restore_prompt),
    CONVERT(R.string.lyrics_convert_to_lrc, R.string.lyrics_convert_prompt),
}

@Composable
internal fun LyricsEditorScreen(
    state: LyricsEditorState,
    service: PlaybackService?,
    viewModel: LyricsViewModel,
) {
    val documents = LocalPlayerDocuments.current
    val editor = state as? LyricsEditorState.Ready
    val title = stringResource(R.string.edit_lyrics)
    var page by rememberSaveable { mutableStateOf(LyricsEditorPage.SOURCE) }
    var confirmation by rememberSaveable { mutableStateOf<LyricsEditorConfirmation?>(null) }
    val format = remember(editor?.source) { lyricsFormat(editor?.source.orEmpty()) }

    GlasmioBottomSheet(
        onDismissRequest = viewModel::closeLyricsEditor,
        title = title,
        fitContent = true,
        skipPartiallyExpanded = true,
        dismissOnBackPress = editor?.working != true,
        dismissOnClickOutside = editor?.working != true,
    ) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerIcon(R.drawable.ic_down, R.string.close, viewModel::closeLyricsEditor, enabled = editor?.working != true)
                PlayerText(
                    title, Modifier.weight(1f), style = GlasmioTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (editor != null && !editor.working) {
                    val exportable = editor.source.isNotBlank()
                    val extra = (if (editor.dirty) 1 else 0) + (if (editor.hasOverride) 1 else 0) +
                        (if (exportable) 1 else 0)
                    OptionsMenu(itemCount = 1 + extra) { close ->
                        MenuAction(R.string.attach_lyrics, close) { documents.chooseLyrics(editor.song.id, intoDraft = true) }
                        if (exportable) MenuAction(R.string.export_lyrics, close, viewModel::requestLyricsExport)
                        if (editor.dirty) {
                            MenuAction(R.string.discard_lyrics_draft, close) { confirmation = LyricsEditorConfirmation.DISCARD }
                        }
                        if (editor.hasOverride) {
                            MenuAction(R.string.restore_original_lyrics, close) { confirmation = LyricsEditorConfirmation.RESTORE }
                        }
                    }
                }
                GlasmioButton(
                    onClick = viewModel::saveLyricsDraft,
                    enabled = editor != null && editor.dirty && !editor.working && editor.source.isNotBlank(),
                ) { PlayerText(stringResource(R.string.save)) }
            }

            if (editor == null) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { GlasmioProgressIndicator() }
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PlayerText(editor.song.title, style = GlasmioTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (editor.recoveredDraft) {
                        PlayerText(
                            stringResource(R.string.lyrics_draft_recovered),
                            color = GlasmioTheme.colors.secondaryContent,
                            style = GlasmioTheme.typography.bodySmall,
                        )
                    }
                    editor.error?.let { PlayerText(stringResource(it), color = GlasmioTheme.colors.destructive) }
                    val hasSyncPage = format.supportsLrcSynchronization || format == LyricsFormat.TTML
                    if (hasSyncPage) {
                        GlasmioSegmentedControl(
                            items = listOf(
                                LyricsEditorPage.SOURCE to stringResource(R.string.lyrics_source),
                                LyricsEditorPage.SYNC to stringResource(R.string.synchronize_lyrics),
                            ),
                            selected = page,
                            onSelected = { page = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    when (if (hasSyncPage) page else LyricsEditorPage.SOURCE) {
                        LyricsEditorPage.SOURCE -> LyricsSourceField(editor, format, viewModel::updateLyricsEditor)
                        LyricsEditorPage.SYNC -> if (format == LyricsFormat.TTML) {
                            GlasmioButton({ confirmation = LyricsEditorConfirmation.CONVERT }, Modifier.fillMaxWidth()) {
                                PlayerText(stringResource(R.string.lyrics_convert_to_lrc))
                            }
                        } else {
                            LyricsSynchronization(editor, service, viewModel::updateLyricsEditor) {
                                page = LyricsEditorPage.SOURCE
                            }
                        }
                    }
                }
            }
        }
    }

    confirmation?.let { action ->
        GlasmioAlertDialog(
            onDismissRequest = { confirmation = null },
            title = stringResource(action.title),
            message = stringResource(action.message),
            buttons = listOf(
                GlasmioAlertButtonSpec(
                    stringResource(R.string.cancel), { confirmation = null }, GlasmioAlertButtonRole.Cancel,
                ),
                GlasmioAlertButtonSpec(
                    stringResource(action.title),
                    {
                        confirmation = null
                        when (action) {
                            LyricsEditorConfirmation.DISCARD -> viewModel.discardLyricsDraft()
                            LyricsEditorConfirmation.RESTORE -> viewModel.restoreOriginalLyrics()
                            LyricsEditorConfirmation.CONVERT -> editor?.let { viewModel.convertTtmlDraft() }
                        }
                    },
                    if (action == LyricsEditorConfirmation.CONVERT) GlasmioAlertButtonRole.Default else GlasmioAlertButtonRole.Destructive,
                ),
            ),
        )
    }
}

@Composable
private fun LyricsSourceField(editor: LyricsEditorState.Ready, format: LyricsFormat, onChange: (String) -> Unit) {
    val label = when (format) {
        LyricsFormat.TEXT -> stringResource(R.string.lyrics_text)
        LyricsFormat.LRC -> stringResource(R.string.lyrics_lrc_source)
        LyricsFormat.TTML -> stringResource(R.string.lyrics_ttml_source)
        LyricsFormat.WEBVTT -> "WebVTT"
        else -> format.extension.uppercase()
    }
    var input by remember(editor.song.id) { mutableStateOf(TextFieldValue(editor.source)) }
    val field = if (input.text == editor.source) input else TextFieldValue(
        editor.source,
        TextRange(input.selection.end.coerceAtMost(editor.source.length)),
    )
    GlasmioGroupedList {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PlayerText(label, style = GlasmioTheme.typography.labelMedium, color = GlasmioTheme.colors.secondaryContent)
            GlasmioEditableText(
                value = field,
                onValueChange = {
                    input = it
                    onChange(it.text)
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 132.dp, max = 340.dp).semantics { contentDescription = label },
                enabled = !editor.working,
                singleLine = false,
                textStyle = GlasmioTheme.typography.bodyLarge.copy(
                    color = GlasmioTheme.colors.content,
                    fontFamily = if (format == LyricsFormat.TEXT) GlasmioTheme.typography.bodyLarge.fontFamily else FontFamily.Monospace,
                ),
            )
        }
    }
}

@Composable
private fun LyricsSynchronization(
    editor: LyricsEditorState.Ready,
    service: PlaybackService?,
    onChange: (String) -> Unit,
    onEditText: () -> Unit,
) {
    val document = remember(editor.source) { LyricSyncDocument(editor.source) }
    val rows = document.rows
    if (rows.isEmpty()) {
        GlasmioButton(onEditText, Modifier.fillMaxWidth()) { PlayerText(stringResource(R.string.lyrics_enter_text)) }
        return
    }
    var selectedLine by rememberSaveable { mutableIntStateOf(rows.first().lineIndex) }
    val selectedIndex = rows.indexOfFirst { it.lineIndex == selectedLine }.coerceAtLeast(0)
    val row = rows[selectedIndex]
    val time = document.firstTime(row)
    val track = service?.queue?.collectAsStateWithLifecycle()?.value?.current?.song
    val playback = service?.state?.collectAsStateWithLifecycle()?.value
    val matchesTrack = track?.id == editor.song.id
    val position = if (matchesTrack && track != null) {
        ((playback?.positionMillis ?: 0) - track.startPositionMillis).coerceAtLeast(0)
    } else null
    val canPause = playback?.canPause == true
    var invalid by remember(row.lineIndex) { mutableStateOf(false) }
    val stamp: (Long, Boolean) -> Unit = { requested, advance ->
        val changed = document.stamp(row, requested)
        if (changed != null) {
            onChange(changed)
            invalid = false
            if (advance) rows.getOrNull(selectedIndex + 1)?.let { selectedLine = it.lineIndex }
        } else invalid = true
    }

    if (position != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PlayerIcon(
                if (canPause) R.drawable.ic_pause else R.drawable.ic_play,
                if (canPause) R.string.pause else R.string.play,
                { service?.takeIf { it.queue.value.current?.song?.id == editor.song.id }?.togglePlayback() },
                size = 38.dp,
            )
            GlasmioButton(
                onClick = {
                    val active = service?.queue?.value?.current?.song
                    if (active?.id == editor.song.id) {
                        stamp(service.state.value.positionMillis - active.startPositionMillis - editor.delayMillis, true)
                    }
                },
                enabled = !editor.working,
            ) { PlayerText(stringResource(R.string.lyrics_stamp_now, formatLrcTime(position))) }
        }
    } else {
        PlayerText(stringResource(R.string.lyrics_play_edited_track), color = GlasmioTheme.colors.secondaryContent)
    }
    if (time != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            GlasmioButton(
                onClick = {
                    if (service?.queue?.value?.current?.song?.id == editor.song.id) {
                        service.seekTo(time + editor.delayMillis)
                        service.play()
                    }
                },
                enabled = matchesTrack && !editor.working,
            ) { PlayerText(stringResource(R.string.lyrics_replay_line)) }
            GlasmioButton({ stamp(time - LYRIC_DELAY_STEP_MILLIS, false) }, enabled = !editor.working) {
                PlayerText(stringResource(R.string.lyric_earlier))
            }
            GlasmioButton({ stamp(time + LYRIC_DELAY_STEP_MILLIS, false) }, enabled = !editor.working) {
                PlayerText(stringResource(R.string.lyric_later))
            }
            GlasmioButton({ onChange(document.clear(row)) }, enabled = !editor.working) {
                PlayerText(stringResource(R.string.lyrics_clear_timestamp))
            }
        }
    }
    if (invalid) PlayerText(stringResource(R.string.lyrics_stamp_outside_range), color = GlasmioTheme.colors.destructive)
    PlayerText(
        stringResource(R.string.lyrics_line_selection, selectedIndex + 1, rows.size),
        color = GlasmioTheme.colors.secondaryContent,
        style = GlasmioTheme.typography.labelMedium,
    )
    val list = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (list.layoutInfo.visibleItemsInfo.none { it.index == selectedIndex }) list.scrollToItem(selectedIndex)
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxWidth().heightIn(max = 350.dp),
        contentPadding = PaddingValues(bottom = 4.dp),
    ) {
        items(rows, key = LyricSyncRow::lineIndex) { item ->
            GlasmioListRow(
                title = item.text,
                detail = document.firstTime(item)?.let(::formatLrcTime) ?: "—",
                modifier = Modifier.semantics { selected = row == item },
                titleColor = if (row == item) GlasmioTheme.colors.accent else GlasmioTheme.colors.content,
                onClick = { selectedLine = item.lineIndex },
                showDisclosure = false,
            )
        }
    }
}
