package com.moriafly.universeplayer.ui.screen.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.PlaylistSyncIssue
import com.moriafly.universeplayer.data.library.PlaylistSyncReport
import com.moriafly.universeplayer.data.playback.AudioPreloadState
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.ui.GlasmioListRow

internal fun LazyListScope.librarySettings(
    preferences: LibraryPreferences,
    viewModel: PlayerViewModel,
    onOpen: (SettingsPage) -> Unit,
) {
    item {
        SettingsGroup {
            SettingLink(Setting.IMPORT, onOpen)
            GlasmioListRow(
                title = stringResource(R.string.refresh_library),
                showDisclosure = false,
                onClick = viewModel::refreshLibrary,
            )
        }
    }
    item {
        SettingsGroup {
            SettingLink(Setting.SORT, onOpen, stringResource(preferences.sort.label))
            SettingSwitch(R.string.sort_descending, preferences.descending) {
                viewModel.setPreferences(preferences.copy(descending = it))
            }
        }
    }
    item { PlaylistFolderSettings(viewModel, onOpen) }
    item { AudioPreloadSettings(preferences, viewModel) }
    item { BackupSettings(viewModel) }
}

@Composable
internal fun ImportOptions() {
    val documents = LocalPlayerDocuments.current
    SettingsGroup {
        GlasmioListRow(stringResource(R.string.open_audio), onClick = documents::openAudio, showDisclosure = false)
        GlasmioListRow(stringResource(R.string.import_folder), onClick = documents::openFolder, showDisclosure = false)
        GlasmioListRow(stringResource(R.string.scan_device), onClick = documents::scanDevice, showDisclosure = false)
    }
}

@Composable
private fun AudioPreloadSettings(preferences: LibraryPreferences, viewModel: PlayerViewModel) {
    val state by viewModel.audioPreload.collectAsStateWithLifecycle()
    val current = state
    val progress = when (current) {
        is AudioPreloadState.Running -> current.progress
        is AudioPreloadState.Complete -> current.progress
        is AudioPreloadState.Cancelled -> current.progress
        is AudioPreloadState.Stopping -> current.progress
        else -> null
    }
    val status = when (current) {
        AudioPreloadState.Idle -> R.string.audio_preload_idle
        is AudioPreloadState.Running -> R.string.audio_preload_running
        is AudioPreloadState.Complete -> R.string.audio_preload_complete
        is AudioPreloadState.Cancelled -> R.string.audio_preload_cancelled
        is AudioPreloadState.Stopping -> R.string.audio_preload_stopping
        AudioPreloadState.Failed -> R.string.audio_preload_failed
    }
    SettingsGroup(R.string.audio_preload_title) {
        SettingSwitch(R.string.audio_preload_automatic, preferences.audioPreloadAfterScan) {
            viewModel.setPreferences(viewModel.preferences.value.copy(audioPreloadAfterScan = it))
        }
        GlasmioListRow(
            title = stringResource(status),
            subtitle = progress?.currentTitle ?: progress?.let {
                stringResource(R.string.audio_preload_result, it.analyzed, it.reused, it.failed)
            } ?: stringResource(R.string.audio_preload_description),
            detail = progress?.let { stringResource(R.string.audio_preload_count, it.processed, it.total) } ?: "—",
            showDisclosure = false,
        )
        val active = current is AudioPreloadState.Running || current is AudioPreloadState.Stopping
        GlasmioListRow(
            title = stringResource(if (active) R.string.audio_preload_stop else if (current is AudioPreloadState.Cancelled) {
                R.string.audio_preload_continue
            } else R.string.audio_preload_start),
            showDisclosure = false,
            enabled = current !is AudioPreloadState.Stopping,
            onClick = if (active) viewModel::cancelAudioPreload else viewModel::startAudioPreload,
        )
    }
}

@Composable
private fun PlaylistFolderSettings(
    viewModel: PlayerViewModel,
    onOpen: (SettingsPage) -> Unit,
) {
    val documents = LocalPlayerDocuments.current
    val sync by viewModel.playlistSync.collectAsStateWithLifecycle()
    SettingsGroup(R.string.playlist_sync) {
        GlasmioListRow(
            title = stringResource(R.string.playlist_sync_choose_folder),
            detail = sync.folderName,
            onClick = documents::choosePlaylistSyncFolder.takeUnless { sync.running },
        )
        if (sync.folder != null) {
            GlasmioListRow(
                title = stringResource(if (sync.running) R.string.playlist_sync_running else R.string.playlist_sync_now),
                onClick = if (sync.running) null else ({ viewModel.syncPlaylists() }),
                showDisclosure = false,
            )
            SettingSwitch(R.string.playlist_sync_automatic, sync.automatic, viewModel::setAutomaticPlaylistSync)
            if (sync.report != null) {
                SettingLink(Setting.SYNC_RESULTS, onOpen)
            }
            GlasmioListRow(
                title = stringResource(R.string.playlist_sync_disconnect),
                onClick = if (sync.running) null else viewModel::removePlaylistSyncFolder,
                showDisclosure = false,
            )
        }
    }
}

internal fun LazyListScope.playlistSyncResults(report: PlaylistSyncReport?) {
    item {
        val summary = report?.let { LocalContext.current.playlistSyncSummary(it) }
            ?: stringResource(R.string.playlist_sync_no_results)
        PlayerText(summary, Modifier.padding(horizontal = IosPageHorizontalPadding))
    }
    items(report?.issues.orEmpty()) { issue ->
        val reason = when (issue.reason) {
            PlaylistSyncIssue.Reason.UNMATCHED_TRACKS -> stringResource(R.string.playlist_sync_unmatched, issue.count)
            PlaylistSyncIssue.Reason.MISSING_FILE -> stringResource(R.string.playlist_sync_missing)
            PlaylistSyncIssue.Reason.UNAVAILABLE -> stringResource(R.string.playlist_sync_unavailable)
            PlaylistSyncIssue.Reason.CHANGED_DURING_SYNC -> stringResource(R.string.playlist_sync_changed)
            PlaylistSyncIssue.Reason.RECOVERY_PENDING -> stringResource(R.string.playlist_sync_recovery_pending, issue.count)
        }
        if (issue.path.isNotBlank()) {
            GlasmioListRow(title = issue.path, subtitle = reason, showDisclosure = false)
        } else {
            PlayerText(reason, Modifier.padding(horizontal = IosPageHorizontalPadding))
        }
    }
}
