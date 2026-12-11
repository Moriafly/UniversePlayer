package com.moriafly.universeplayer.ui.screen.riplogs

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.AlbumRipLog
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.RipLog
import com.moriafly.universeplayer.data.library.readRipLogText
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AlbumRipLogsViewModel(
    private val application: Application,
    private val albumId: UUID,
) : AndroidViewModel(application) {
    private val library = MusicLibraryRepository(PlayerDatabase.getInstance(application))
    private val status = MutableStateFlow(ImportState())
    private val documents = library.observeRipLogs(albumId)
        .map { logs -> logs.map { RipLogDocument(it, RipLog.parse(it.text)) } }
        .flowOn(Dispatchers.Default)
    val uiState = combine(documents, status) { logs, state ->
        AlbumRipLogsUiState.Success(logs, state.importing, state.error)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), AlbumRipLogsUiState.Loading)

    fun attach(uri: Uri) {
        if (status.value.importing) return
        status.value = ImportState(importing = true)
        viewModelScope.launch {
            try {
                val log = withContext(Dispatchers.IO) {
                    val source = readRipLogText(application, uri) ?: return@withContext null
                    if (RipLog.parse(source) == null) return@withContext null
                    val name = application.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    val fileName = name?.takeIf(String::isNotBlank) ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
                    AlbumRipLog(albumId, uri.toString(), fileName, source)
                }
                if (log == null) {
                    status.value = ImportState(error = RipLogImportError.INVALID)
                } else {
                    library.attachRipLog(log)
                    status.value = ImportState()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                status.value = ImportState(error = RipLogImportError.READ_FAILED)
            }
        }
    }

    private data class ImportState(val importing: Boolean = false, val error: RipLogImportError? = null)
}
