package com.moriafly.universeplayer.ui.screen.riplogs

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.RipLog
import com.moriafly.universeplayer.data.library.RipLogAccuracy
import com.moriafly.universeplayer.data.library.RipLogResult
import com.moriafly.universeplayer.data.library.RipLogTool
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.ScreenList
import com.moriafly.universeplayer.ui.main.LocalDocument
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import java.util.UUID

private const val ClipboardTextLimit = 200_000
private const val RawLinesPerRow = 24

@Composable
internal fun AlbumRipLogsScreen(
    albumId: UUID,
    albumTitle: String,
    sourceUri: String?,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    viewModel: AlbumRipLogsViewModel = viewModel(
        key = "album-rip-logs:$albumId",
        factory = viewModelFactory {
            initializer { AlbumRipLogsViewModel(checkNotNull(this[APPLICATION_KEY]), albumId) }
        },
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val success = state as? AlbumRipLogsUiState.Success
    var raw by rememberSaveable(albumId, sourceUri) { mutableStateOf(false) }
    val selected = success?.documents?.firstOrNull { it.source.sourceUri == sourceUri }
    val report = selected?.report
    val rawText = selected?.source?.text?.takeIf { raw || report == null }
    val rawSections = remember(rawText) {
        rawText?.lineSequence()?.chunked(RawLinesPerRow) { it.joinToString("\n") }?.toList().orEmpty()
    }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(remember { LocalDocument() }) { result ->
        result?.let(viewModel::attach)
    }
    ScreenList(
        title = stringResource(R.string.rip_logs),
        listState = listState,
        bottomPadding = bottomPadding,
        onNavigateBack = onBack,
        actions = {
            if (selected == null) {
                GlasmioIconButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = success?.importing == false) {
                    SfIcon("plus", stringResource(R.string.rip_log_attach))
                }
            } else {
                if (report != null) {
                    GlasmioIconButton(onClick = {
                        raw = !raw
                        listState.requestScrollToItem(0)
                    }) {
                        SfIcon(
                            if (raw) "list.bullet" else "doc.plaintext",
                            stringResource(if (raw) R.string.rip_log_show_report else R.string.rip_log_show_raw),
                        )
                    }
                }
                if (selected.source.text.length <= ClipboardTextLimit) {
                    GlasmioIconButton(onClick = {
                        val label = selected.source.fileName.ifBlank { context.getString(R.string.rip_logs) }
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText(label, selected.source.text))
                    }) {
                        SfIcon("doc.on.doc", stringResource(R.string.rip_log_copy))
                    }
                }
            }
        },
    ) {
        if (success == null) {
            item(key = "album_status") { GlasmioProgressIndicator() }
        } else if (selected == null) {
            ripLogList(success, albumTitle) { document ->
                onOpen(document.source.sourceUri)
            }
        } else if (rawText != null || report == null) {
            items(rawSections) { RawRipLog(it) }
        } else {
            ripLogReport(report, selected.source.fileName)
        }
    }
}

private fun LazyListScope.ripLogList(
    state: AlbumRipLogsUiState.Success,
    title: String,
    onSelect: (RipLogDocument) -> Unit,
) {
    item(key = "album_status") {
        val status = when {
            state.importing -> R.string.rip_log_importing
            state.error == RipLogImportError.INVALID -> R.string.rip_log_invalid
            state.error == RipLogImportError.READ_FAILED -> R.string.rip_log_read_failed
            state.documents.isEmpty() -> R.string.rip_log_empty
            else -> null
        }
        GlasmioListRow(
            title = title,
            subtitle = status?.let { stringResource(it) },
            showDisclosure = false,
            trailing = if (state.importing) ({ GlasmioProgressIndicator(size = 18.dp) }) else null,
        )
    }
    items(state.documents, key = { it.source.sourceUri }) { document ->
        val tool = document.report?.tool?.let { stringResource(it.title) }
        GlasmioListRow(
            title = document.source.fileName.ifBlank { tool ?: stringResource(R.string.rip_logs) },
            subtitle = document.report?.date,
            detail = tool,
            systemName = "doc.text",
            onClick = { onSelect(document) },
        )
    }
}

private fun LazyListScope.ripLogReport(report: RipLog, fileName: String) {
    item(key = "report_title") {
        val tool = stringResource(report.tool.title)
        GlasmioListRow(
            title = fileName.ifBlank { tool },
            subtitle = report.date,
            detail = tool,
            showDisclosure = false,
        )
    }
    item(key = "report_results") {
        RipLogField(R.string.rip_log_extraction, stringResource(report.result.title))
    }
    item(key = "report_accuracy") {
        RipLogField(R.string.rip_log_accurate_rip, stringResource(report.reportedAccuracy.title))
    }
    if (report.version.isNotBlank() || report.drive != null || report.readMode != null || report.readOffset != null ||
        report.accurateStream != null || report.defeatAudioCache != null || report.useC2Pointers != null
    ) {
        item(key = "drive_heading") { GlasmioSectionTitle(stringResource(R.string.rip_log_drive_settings)) }
        ripLogField("version", R.string.rip_log_version, report.version.ifBlank { null })
        ripLogField("drive", R.string.rip_log_drive, report.drive)
        ripLogField("mode", R.string.rip_log_read_mode, report.readMode)
        ripLogField("offset", R.string.rip_log_read_offset, report.readOffset)
        ripLogField("accurate_stream", R.string.rip_log_accurate_stream, report.accurateStream)
        ripLogField("cache", R.string.rip_log_cache, report.defeatAudioCache)
        ripLogField("c2", R.string.rip_log_c2, report.useC2Pointers)
    }
    for ((index, track) in report.tracks.withIndex()) {
        item(key = "track_$index") {
            val number = track.number
            GlasmioSectionTitle(
                if (number == null) stringResource(R.string.rip_log_range) else stringResource(R.string.rip_log_track, number),
            )
        }
        ripLogField("file_$index", R.string.rip_log_file, track.fileName)
        ripLogField("quality_$index", R.string.rip_log_track_quality, track.quality)
        ripLogField("test_crc_$index", R.string.rip_log_test_crc, track.testCrc)
        ripLogField("copy_crc_$index", R.string.rip_log_copy_crc, track.copyCrc)
        track.crcMatches?.let { matches ->
            item(key = "crc_result_$index") {
                RipLogField(R.string.rip_log_crc_comparison, stringResource(
                    if (matches) R.string.rip_log_crc_agrees else R.string.rip_log_crc_differs,
                ))
            }
        }
        if (track.hasError) {
            item(key = "error_$index") { RipLogField(R.string.rip_log_extraction, stringResource(R.string.rip_log_errors)) }
        }
        if (track.accuracy != RipLogAccuracy.UNKNOWN) {
            item(key = "accuracy_$index") { RipLogField(R.string.rip_log_accurate_rip, stringResource(track.accuracy.title)) }
        }
        ripLogField("confidence_$index", R.string.rip_log_confidence, track.confidence?.toString())
    }
}

private fun LazyListScope.ripLogField(key: String, @StringRes label: Int, text: String?) {
    if (text != null) item(key = key) { RipLogField(label, text) }
}

@Composable
private fun RipLogField(@StringRes label: Int, text: String) {
    GlasmioListRow(title = stringResource(label), subtitle = text, showDisclosure = false)
}

@Composable
private fun RawRipLog(text: String) {
    PlayerText(
        text = text.ifEmpty { " " },
        modifier = Modifier.padding(horizontal = IosPageHorizontalPadding),
        style = GlasmioTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
    )
}

private val RipLogTool.title: Int
    get() = when (this) {
        RipLogTool.EAC -> R.string.rip_log_eac
        RipLogTool.XLD -> R.string.rip_log_xld
    }

private val RipLogResult.title: Int
    get() = when (this) {
        RipLogResult.ERROR -> R.string.rip_log_errors
        RipLogResult.NO_ERROR_REPORTED -> R.string.rip_log_no_errors
        RipLogResult.UNKNOWN -> R.string.rip_log_no_status
    }

private val RipLogAccuracy.title: Int
    get() = when (this) {
        RipLogAccuracy.MATCH -> R.string.rip_log_accuracy_match
        RipLogAccuracy.MISMATCH -> R.string.rip_log_accuracy_mismatch
        RipLogAccuracy.UNKNOWN -> R.string.rip_log_no_status
    }
