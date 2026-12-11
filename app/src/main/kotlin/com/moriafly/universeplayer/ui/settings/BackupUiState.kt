package com.moriafly.universeplayer.ui.settings

import com.moriafly.universeplayer.data.backup.BackupPreview

internal data class BackupUiState(
    val canReturn: Boolean = false,
    val working: Boolean = false,
    val preview: BackupPreview? = null,
)
