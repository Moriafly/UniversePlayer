package com.moriafly.universeplayer.data.playback

import android.content.Context
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

internal data class AudioPreloadProgress(
    val total: Int = 0,
    val analyzed: Int = 0,
    val reused: Int = 0,
    val failed: Int = 0,
    val currentTitle: String? = null,
) {
    val processed: Int get() = analyzed + reused + failed
}

internal sealed interface AudioPreloadState {
    data object Idle : AudioPreloadState
    data class Running(val progress: AudioPreloadProgress) : AudioPreloadState
    data class Complete(val progress: AudioPreloadProgress) : AudioPreloadState
    data class Cancelled(val progress: AudioPreloadProgress) : AudioPreloadState
    data class Stopping(val progress: AudioPreloadProgress) : AudioPreloadState
    data object Failed : AudioPreloadState
}

internal class LibraryAudioPreloader(
    private val context: Context,
    private val library: MusicLibraryRepository,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow<AudioPreloadState>(AudioPreloadState.Idle)
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var scanQueued = false

    fun start() {
        val running = job
        if (running != null) {
            if (!running.isCancelled) scanQueued = true
            return
        }
        mutableState.value = AudioPreloadState.Running(AudioPreloadProgress())
        val launched = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var progress = AudioPreloadProgress()
            try {
                do {
                    scanQueued = false
                    val songs = library.observeSongs().first()
                    preloadLibraryAudio(context, songs).collect { result ->
                        progress = result
                        mutableState.value = AudioPreloadState.Running(result)
                    }
                } while (scanQueued)
                mutableState.value = AudioPreloadState.Complete(progress.copy(currentTitle = null))
            } catch (error: CancellationException) {
                mutableState.value = AudioPreloadState.Cancelled(progress.copy(currentTitle = null))
                throw error
            } catch (_: Exception) {
                mutableState.value = AudioPreloadState.Failed
            } finally {
                job = null
            }
        }
        job = launched.takeUnless { it.isCompleted }
    }

    fun cancel() {
        val running = mutableState.value as? AudioPreloadState.Running
        if (running != null && job?.isActive == true) {
            scanQueued = false
            mutableState.value = AudioPreloadState.Stopping(running.progress.copy(currentTitle = null))
            job?.cancel()
        }
    }
}

internal fun preloadLibraryAudio(context: Context, songs: List<Song>) = flow {
    var progress = AudioPreloadProgress(total = songs.size)
    emit(progress)
    for (song in songs) {
        currentCoroutineContext().ensureActive()
        progress = progress.copy(currentTitle = song.title)
        emit(progress)
        progress = try {
            when (LocalTrackAnalysis.preload(context, song)) {
                PreloadOutcome.ANALYZED -> progress.copy(analyzed = progress.analyzed + 1)
                PreloadOutcome.REUSED -> progress.copy(reused = progress.reused + 1)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            progress.copy(failed = progress.failed + 1)
        }
        emit(progress)
    }
}
