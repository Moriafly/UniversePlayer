package com.moriafly.universeplayer.ui.screen.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle

@Composable
internal fun BackupSettings(
    viewModel: PlayerViewModel,
) {
    val documents = LocalPlayerDocuments.current
    val state by viewModel.backupState.collectAsStateWithLifecycle()
    val pending by viewModel.filesToReconnect.collectAsStateWithLifecycle(0)
    var confirmReturn by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier.padding(horizontal = IosPageHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        GlasmioSectionTitle(stringResource(R.string.backup_title))
        GlasmioGroupedList {
            GlasmioListRow(
                title = stringResource(R.string.backup_export),
                onClick = documents::saveBackup,
                enabled = !state.working,
                showTopSeparator = false,
            )
            GlasmioListRow(
                title = stringResource(R.string.backup_open),
                onClick = documents::openBackup,
                enabled = !state.working,
            )
            if (state.canReturn) {
                GlasmioListRow(
                    title = stringResource(R.string.backup_previous),
                    onClick = { confirmReturn = true },
                    enabled = !state.working,
                )
            }
            if (pending > 0) {
                GlasmioListRow(
                    title = stringResource(R.string.backup_reconnect),
                    subtitle = stringResource(R.string.backup_pending_files, pending),
                    onClick = documents::openFolder,
                    enabled = !state.working,
                )
            }
            if (state.working) {
                GlasmioListRow(
                    title = stringResource(R.string.backup_working),
                    trailing = { GlasmioProgressIndicator(size = 18.dp) },
                )
            }
        }
        PlayerText(
            stringResource(R.string.backup_contents),
            modifier = Modifier.padding(horizontal = 16.dp),
            style = GlasmioTheme.typography.bodySmall,
            color = GlasmioTheme.colors.secondaryContent,
        )
    }
    if (confirmReturn) {
        GlasmioAlertDialog(
            onDismissRequest = { confirmReturn = false },
            title = stringResource(R.string.backup_previous),
            message = stringResource(R.string.backup_switch_confirmation),
            buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), { confirmReturn = false }, GlasmioAlertButtonRole.Cancel),
                GlasmioAlertButtonSpec(stringResource(R.string.backup_switch), {
                    confirmReturn = false
                    viewModel.returnToPreviousLibrary()
                }),
            ),
        )
    }
}

@Composable
internal fun BackupRestorePreview(viewModel: PlayerViewModel) {
    val state by viewModel.backupState.collectAsStateWithLifecycle()
    val preview = state.preview ?: return
    val context = LocalContext.current
    val date = DateUtils.formatDateTime(context, preview.createdAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)
    GlasmioAlertDialog(
        onDismissRequest = viewModel::discardBackupPreview,
        title = stringResource(R.string.backup_restore_confirm),
        message = stringResource(R.string.backup_switch_confirmation),
        buttons = listOf(
            GlasmioAlertButtonSpec(
                stringResource(R.string.cancel),
                viewModel::discardBackupPreview,
                GlasmioAlertButtonRole.Cancel,
                enabled = !state.working,
            ),
            GlasmioAlertButtonSpec(stringResource(R.string.backup_switch), viewModel::restoreBackup, enabled = !state.working),
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PlayerText(date, style = GlasmioTheme.typography.bodyMedium)
            PlayerText(stringResource(R.string.backup_preview_counts, preview.songs, preview.playlists))
            if (preview.filesToReconnect > 0) {
                PlayerText(stringResource(R.string.backup_pending_files, preview.filesToReconnect))
            }
        }
    }
}
