package com.moriafly.universeplayer.player

import android.app.Application
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.audio.NativeAudioProbe
import com.moriafly.universeplayer.data.playback.RecentAudioRepository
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
    private val player = ExoPlayer.Builder(application).build().apply {
        setAudioAttributes(AudioAttributes.DEFAULT, true)
        setHandleAudioBecomingNoisy(true)
        trackSelectionParameters = trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
    }

    private val _uiState = MutableStateFlow<PlayerUiState>(PlayerUiState.Loading)
    val uiState = _uiState.asStateFlow()
    private var openAudioJob: Job? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                _uiState.update { state ->
                    if (state is PlayerUiState.Ready) {
                        state.copy(
                            playWhenReady = player.playWhenReady && player.playerError == null &&
                                player.playbackState != Player.STATE_ENDED,
                            playbackFailed = player.playerError != null,
                        )
                    } else {
                        state
                    }
                }
            }
        })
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
                    probeAudio(uri)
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
            probeAudio(uri)
        }
    }

    fun togglePlayback() {
        when {
            player.playbackState == Player.STATE_ENDED -> {
                player.seekToDefaultPosition()
                player.play()
            }
            player.playWhenReady && player.playerError == null -> player.pause()
            else -> {
                if (player.playerError != null) {
                    player.prepare()
                }
                player.play()
            }
        }
    }

    fun pause() = player.pause()

    override fun onCleared() {
        player.release()
    }

    private fun prepare(uri: Uri, displayName: String) {
        player.pause()
        _uiState.value = PlayerUiState.Ready(
            displayName = displayName,
            playWhenReady = false,
            playbackFailed = false,
            audioDetected = null,
            message = null,
        )
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
    }

    private suspend fun probeAudio(uri: Uri) {
        val audioDetected = withContext(Dispatchers.IO) {
            NativeAudioProbe.detect(contentResolver = resolver, uri = uri)
        }
        _uiState.update { state ->
            (state as PlayerUiState.Ready).copy(audioDetected = audioDetected)
        }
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
        playWhenReady = false,
        playbackFailed = false,
        audioDetected = null,
        message = message,
    )
}
