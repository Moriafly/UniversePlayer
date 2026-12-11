package com.moriafly.universeplayer.ui.screen.riplogs

import com.moriafly.universeplayer.data.entity.AlbumRipLog
import com.moriafly.universeplayer.data.library.RipLog

internal sealed interface AlbumRipLogsUiState {
    data object Loading : AlbumRipLogsUiState
    data class Success(val documents: List<RipLogDocument>, val importing: Boolean, val error: RipLogImportError?) : AlbumRipLogsUiState
}

internal data class RipLogDocument(val source: AlbumRipLog, val report: RipLog?)

internal enum class RipLogImportError { INVALID, READ_FAILED }
