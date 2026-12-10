package com.moriafly.universeplayer.player

import android.app.Application
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.playback.RecentAudioRepository
import com.moriafly.universeplayer.playback.AudioPlayer
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.PlaybackPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PlayerViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private val player = AudioPlayer(application)

    private val _uiState = MutableStateFlow<PlayerUiState>(PlayerUiState.Loading)
    val uiState = _uiState.asStateFlow()
    private var openAudioJob: Job? = null

    init {
        viewModelScope.launch {
            player.state.collect { playback ->
                _uiState.update { state ->
                    if (state is PlayerUiState.Ready) state.copy(playback = playback) else state
                }
            }
        }
        openAudioJob = viewModelScope.launch {
            val recent = try {
                RecentAudioRepository.get(getApplication())
            } catch (_: SQLiteException) {
                _uiState.value = emptyState(R.string.recent_audio_unavailable)
                return@launch
            }
            if (recent == null) {
                _uiState.value = emptyState()
            } else {
                val uri = recent.uri.toUri()
                if (RecentAudioRepository.hasReadGrant(context = getApplication(), uri = uri)) {
                    prepare(uri = uri, displayName = recent.displayName)
                } else {
                    _uiState.value = emptyState(R.string.recent_audio_unavailable)
                }
            }
        }
    }

    fun openAudio(uri: Uri) {
        openAudioJob?.cancel()
        openAudioJob = viewModelScope.launch {
            val displayName = withContext(Dispatchers.IO) { queryDisplayName(uri) }
            prepare(uri = uri, displayName = displayName)
            saveRecentAudio(uri = uri, displayName = displayName)
        }
    }

    fun togglePlayback() {
        val state = _uiState.value as? PlayerUiState.Ready ?: return
        when (player.state.value.phase) {
            PlaybackPhase.PREPARING, PlaybackPhase.PLAYING -> player.pause()
            else -> player.play(state.dsdOutput)
        }
    }

    fun setDsdOutput(output: DsdOutput) {
        val state = _uiState.value as? PlayerUiState.Ready ?: return
        if (state.dsdOutput == output) return
        player.stop()
        _uiState.update { current ->
            (current as PlayerUiState.Ready).copy(playback = player.state.value, dsdOutput = output)
        }
    }

    fun pause() = player.pause()

    override fun onCleared() {
        player.close()
    }

    private fun prepare(uri: Uri, displayName: String) {
        player.load(uri)
        val previous = _uiState.value as? PlayerUiState.Ready
        _uiState.value = PlayerUiState.Ready(
            displayName = displayName,
            playback = player.state.value,
            dsdOutput = previous?.dsdOutput ?: DsdOutput.D2P,
            message = null,
        )
    }


    private suspend fun saveRecentAudio(uri: Uri, displayName: String) {
        try {
            RecentAudioRepository.save(
                context = getApplication(),
                uri = uri,
                displayName = displayName,
            )
        } catch (_: SQLiteException) {
            showSaveError()
        } catch (_: SecurityException) {
            showSaveError()
        }
    }

    private fun showSaveError() {
        _uiState.update { state ->
            state as PlayerUiState.Ready
            state.copy(message = state.message ?: R.string.recent_audio_save_failed)
        }
    }

    private fun queryDisplayName(uri: Uri): String = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        } ?: fallbackDisplayName(uri)
    } catch (_: SecurityException) {
        fallbackDisplayName(uri)
    }

    private fun fallbackDisplayName(uri: Uri): String =
        uri.lastPathSegment ?: getApplication<Application>().getString(R.string.app_name)

    private fun emptyState(message: Int? = null) = PlayerUiState.Ready(
        displayName = null,
        playback = player.state.value,
        dsdOutput = DsdOutput.D2P,
        message = message,
    )
}
