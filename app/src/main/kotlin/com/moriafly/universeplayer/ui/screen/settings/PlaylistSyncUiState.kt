package com.moriafly.universeplayer.ui.screen.settings

import android.content.Context
import android.net.Uri
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.PlaylistSyncReport

internal data class PlaylistSyncUiState(
    val folder: Uri?,
    val folderName: String?,
    val automatic: Boolean,
    val running: Boolean = false,
    val report: PlaylistSyncReport? = null,
)

internal fun Context.playlistSyncSummary(report: PlaylistSyncReport): String =
    if (report.imported + report.exported + report.conflicts == 0 && report.issues.isEmpty()) {
        getString(R.string.playlist_sync_up_to_date)
    } else {
        getString(
            R.string.playlist_sync_summary,
            report.imported,
            report.exported,
            report.conflicts,
            report.issues.size,
        )
    }
