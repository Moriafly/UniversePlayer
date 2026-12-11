package com.moriafly.universeplayer.ui.screen.trackanalysis

import android.content.Context
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.LocalTrackAnalysis
import com.moriafly.universeplayer.playback.EmbeddedReplayGain
import com.moriafly.universeplayer.playback.readEmbeddedReplayGain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class TrackAnalysisViewModel(context: Context) : ViewModel() {
    private val context = context.applicationContext
    private val library = MusicLibraryRepository(PlayerDatabase.getInstance(this.context))
    private val mutableUiState = MutableStateFlow<TrackAnalysisUiState>(TrackAnalysisUiState.Loading())
    val uiState = mutableUiState.asStateFlow()
    private var job: Job? = null

    fun analyze(song: Song, refresh: Boolean = false, requireSpectrogram: Boolean = false) {
        job?.cancel()
        val previous = if (refresh || requireSpectrogram) when (val state = mutableUiState.value) {
            is TrackAnalysisUiState.Success -> state.report
            is TrackAnalysisUiState.Failure -> state.previous
            is TrackAnalysisUiState.Loading -> state.previous
        } else null
        mutableUiState.value = TrackAnalysisUiState.Loading(previous = previous)
        job = viewModelScope.launch {
            val progress = Channel<Int?>(Channel.CONFLATED)
            val progressUpdates = launch {
                for (value in progress) {
                    mutableUiState.value = TrackAnalysisUiState.Loading(value, previous)
                }
            }
            try {
                val source = library.getSong(song.id) ?: song
                val report = LocalTrackAnalysis.load(
                    context = context,
                    song = source,
                    refresh = refresh,
                    requireSpectrogram = requireSpectrogram,
                ) { progress.trySend(it) }
                mutableUiState.value = TrackAnalysisUiState.Success(source, report, readReplayGainTags(source))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableUiState.value = TrackAnalysisUiState.Failure(previous)
            } finally {
                progressUpdates.cancel()
                progress.close()
            }
        }
    }

    fun reloadWrittenTags(song: Song) {
        val current = mutableUiState.value as? TrackAnalysisUiState.Success ?: return
        if (current.song.id != song.id || current.song.uri != song.uri || current.song.playbackRange != song.playbackRange) return
        job?.cancel()
        job = viewModelScope.launch {
            val embedded = readReplayGainTags(song)
            if (mutableUiState.value === current) {
                mutableUiState.value = current.copy(song = song, embeddedReplayGain = embedded)
            }
        }
    }

    private suspend fun readReplayGainTags(song: Song): EmbeddedReplayGain? = try {
        readEmbeddedReplayGain(context.contentResolver, song.uri.toUri())
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    fun close() {
        job?.cancel()
        job = null
        mutableUiState.value = TrackAnalysisUiState.Loading()
    }
}
