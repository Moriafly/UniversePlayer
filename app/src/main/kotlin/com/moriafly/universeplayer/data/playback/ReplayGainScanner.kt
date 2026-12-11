package com.moriafly.universeplayer.data.playback

import android.content.Context
import android.content.SharedPreferences
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.AudioTrackAnalysis
import com.moriafly.universeplayer.playback.LoudnessHistogram
import com.moriafly.universeplayer.playback.ReplayGainAdjustment
import kotlin.math.pow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

internal data class ReplayGainScanProgress(
    val total: Int,
    val processed: Int = 0,
    val tracks: Int = 0,
    val albums: Int = 0,
) {
    val skipped: Int get() = processed - tracks
}

internal sealed interface ReplayGainScanState {
    data object Idle : ReplayGainScanState
    data class Running(val progress: ReplayGainScanProgress) : ReplayGainScanState
    data class Complete(val progress: ReplayGainScanProgress) : ReplayGainScanState
    data object Cancelled : ReplayGainScanState
    data object Failed : ReplayGainScanState
}

internal fun scanReplayGain(
    context: Context,
    preferences: SharedPreferences,
    songs: List<Song>,
) = flow {
    val results = ReplayGainCatalog.Scan(preferences)
    var progress = ReplayGainScanProgress(total = songs.size)
    emit(ReplayGainScanState.Running(progress))
    for ((albumId, members) in songs.groupBy(Song::albumId)) {
        val histograms = mutableListOf<LoudnessHistogram>()
        var albumPeak: Double? = null
        for (song in members) {
            currentCoroutineContext().ensureActive()
            val report = try {
                LocalTrackAnalysis.replayGainSource(context, song)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            val peak = report?.linearTruePeak
            val gain = report?.suggestedReplayGain
            if (gain != null) results.track(song, gain)
            if (albumId != null) {
                report?.loudnessHistogram?.let(histograms::add)
                if (peak != null) albumPeak = maxOf(albumPeak ?: 0.0, peak)
            }
            progress = progress.copy(processed = progress.processed + 1, tracks = progress.tracks + if (gain == null) 0 else 1)
            emit(ReplayGainScanState.Running(progress))
        }
        if (albumId != null && histograms.size == members.size) {
            val lufs = LoudnessHistogram.integratedLufs(histograms)
            if (lufs != null) {
                results.album(albumId, members, ReplayGainAdjustment(ReplayGainReferenceLufs - lufs, albumPeak))
                progress = progress.copy(albums = progress.albums + 1)
            }
        }
    }
    currentCoroutineContext().ensureActive()
    results.publish()
    emit(ReplayGainScanState.Complete(progress))
}.flowOn(Dispatchers.IO)

internal const val ReplayGainCatalogName = "measured_replay_gain"
internal const val ReplayGainReferenceLufs = -18.0

internal val AudioTrackAnalysis.suggestedReplayGain: ReplayGainAdjustment?
    get() = integratedLufs?.let { ReplayGainAdjustment(ReplayGainReferenceLufs - it, linearTruePeak) }

private val AudioTrackAnalysis.linearTruePeak: Double?
    get() = truePeakDbtp?.let { 10.0.pow(it / 20.0) }
