package com.moriafly.universeplayer.ui.screen.settings

import android.content.ContentResolver
import android.content.IntentSender
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.ReplayGainTagBatch
import com.moriafly.universeplayer.data.playback.ReplayGainTagEntry
import com.moriafly.universeplayer.data.playback.ReplayGainTagOutcome
import com.moriafly.universeplayer.data.playback.ReplayGainTagPlan
import com.moriafly.universeplayer.data.playback.inReplayGainWriteTree
import com.moriafly.universeplayer.playback.ReplayGainAdjustment
import com.moriafly.universeplayer.player.PlaybackService
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface ReplayGainTagState {
    data object Idle : ReplayGainTagState
    data object Preparing : ReplayGainTagState
    data object SavingLocally : ReplayGainTagState
    data object SavedLocally : ReplayGainTagState
    data object SourceChanged : ReplayGainTagState
    data class Review(val files: Int, val unavailable: Int) : ReplayGainTagState
    data class Writing(val processed: Int, val total: Int, val awaitingAccess: Boolean = false) : ReplayGainTagState
    data class Finished(
        val report: ReplayGainTagReport,
        val stopped: Boolean,
        val refreshedTrack: Song? = null,
    ) : ReplayGainTagState
    data object Failed : ReplayGainTagState
}

internal data class ReplayGainWorkState(
    val trackId: UUID? = null,
    val status: ReplayGainTagState = ReplayGainTagState.Idle,
    val isLocalSave: Boolean = false,
) {
    val busy: Boolean get() = status == ReplayGainTagState.Preparing || status == ReplayGainTagState.SavingLocally ||
        status is ReplayGainTagState.Review || status is ReplayGainTagState.Writing
}

internal data class ReplayGainTagReport(
    val written: Int = 0,
    val unchanged: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val refreshFailed: Int = 0,
    val backupRetained: Boolean = false,
)

internal sealed interface ReplayGainTagAccess {
    data class Media(val sender: IntentSender) : ReplayGainTagAccess
    data class Folder(val initialUri: Uri) : ReplayGainTagAccess
}

internal sealed interface ReplayGainTagGrant {
    data object Media : ReplayGainTagGrant
    data class Folder(val uri: Uri) : ReplayGainTagGrant
    data object Denied : ReplayGainTagGrant
}

internal class ReplayGainTagWork(
    private val resolver: ContentResolver,
    private val scope: CoroutineScope,
    private val batch: ReplayGainTagBatch,
    private val songs: Flow<List<Song>>,
    private val playback: StateFlow<PlaybackService?>,
) {
    private val mutableState = MutableStateFlow(ReplayGainWorkState())
    val state = mutableState.asStateFlow()
    private val access = Channel<ReplayGainTagAccess>(Channel.BUFFERED)
    val accessRequests = access.receiveAsFlow()
    private var pendingAccess: CompletableDeferred<ReplayGainTagGrant>? = null
    private var job: Job? = null
    private var plan: ReplayGainTagPlan? = null
    val isBusy: Boolean get() = job != null || plan != null

    fun prepare() = prepare(trackId = null) { batch.prepare(songs.first()) }

    fun prepareTrack(song: Song, adjustment: ReplayGainAdjustment) = prepare(song.id) {
        batch.prepareTrack(songs.first(), song, adjustment)
    }

    fun saveTrack(song: Song, adjustment: ReplayGainAdjustment) {
        if (isBusy) return
        mutableState.value = ReplayGainWorkState(song.id, ReplayGainTagState.SavingLocally, isLocalSave = true)
        launch {
            val saved = batch.saveTrack(song, adjustment)
            if (saved) playback.value?.refreshMeasuredReplayGain()
            show(if (saved) ReplayGainTagState.SavedLocally else ReplayGainTagState.SourceChanged)
        }
    }

    private fun prepare(trackId: UUID?, preparePlan: suspend () -> ReplayGainTagPlan) {
        if (isBusy) return
        mutableState.value = ReplayGainWorkState(trackId, ReplayGainTagState.Preparing)
        launch {
            val prepared = preparePlan()
            if (prepared.entries.isEmpty()) {
                if (trackId != null) {
                    show(ReplayGainTagState.SourceChanged)
                } else {
                    show(ReplayGainTagState.Finished(ReplayGainTagReport(skipped = prepared.unavailable), stopped = false))
                }
            } else {
                plan = prepared
                show(ReplayGainTagState.Review(prepared.entries.size, prepared.unavailable))
            }
        }
    }

    fun dismissReview() {
        if (plan == null) return
        plan = null
        mutableState.value = ReplayGainWorkState()
    }

    fun confirm() {
        val confirmed = plan ?: return
        plan = null
        launch { write(confirmed) }
    }

    fun stop() {
        if (pendingAccess == null) job?.cancel()
    }

    suspend fun stopForLibrarySwitch() {
        dismissReview()
        job?.cancelAndJoin()
        if (mutableState.value.busy) mutableState.value = ReplayGainWorkState()
    }

    fun onGrant(grant: ReplayGainTagGrant) {
        pendingAccess?.complete(grant)
    }

    private fun show(status: ReplayGainTagState) {
        mutableState.value = mutableState.value.copy(status = status)
    }

    private fun launch(block: suspend () -> Unit) {
        val launched = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                show(ReplayGainTagState.Failed)
            } finally {
                job = null
            }
        }
        job = launched.takeUnless { it.isCompleted }
    }

    private suspend fun write(confirmed: ReplayGainTagPlan) {
        var report = ReplayGainTagReport(skipped = confirmed.unavailable)
        val refreshed = mutableMapOf<UUID, Song>()
        var processed = 0
        val total = confirmed.entries.size
        val denied = mutableListOf<ReplayGainTagEntry>()
        var validAlbums = emptySet<UUID>()
        val working = ReplayGainTagState.Writing(0, total)
        show(working)

        suspend fun writeOne(entry: ReplayGainTagEntry, target: Uri?, retry: Boolean = false) {
            currentCoroutineContext().ensureActive()
            // Keep the file transaction, library refresh and result accounting together when stopping the batch.
            withContext(NonCancellable) {
                val adjustment = entry.adjustment.copy(album = entry.adjustment.album.takeIf { entry.song.albumId in validAlbums })
                val outcome = if (target == null || adjustment.track == null && adjustment.album == null) {
                    ReplayGainTagOutcome.SKIPPED
                } else {
                    val targetEntry = entry.copy(adjustment = adjustment)
                    val service = playback.value
                    val result = if (service == null) batch.write(targetEntry, target) else {
                        service.editAudioFile(entry.song.uri) { batch.write(targetEntry, target) }
                    }
                    result.refreshedSong?.let { refreshed[it.id] = it }
                    result.outcome
                }
                if (outcome == ReplayGainTagOutcome.ACCESS_REQUIRED && !retry) {
                    denied += entry
                    return@withContext
                }
                report = when (outcome) {
                    ReplayGainTagOutcome.WRITTEN -> report.copy(written = report.written + 1)
                    ReplayGainTagOutcome.UNCHANGED -> report.copy(unchanged = report.unchanged + 1)
                    ReplayGainTagOutcome.SKIPPED, ReplayGainTagOutcome.ACCESS_REQUIRED -> report.copy(skipped = report.skipped + 1)
                    ReplayGainTagOutcome.REFRESH_FAILED -> report.copy(written = report.written + 1, refreshFailed = report.refreshFailed + 1)
                    ReplayGainTagOutcome.FAILED -> report.copy(failed = report.failed + 1)
                    ReplayGainTagOutcome.BACKUP_RETAINED -> report.copy(failed = report.failed + 1, backupRetained = true)
                }
                processed++
                show(working.copy(processed = processed))
            }
        }

        try {
            validAlbums = batch.albumsStillCurrent(confirmed, confirmed.entries, refreshed)
            for (entry in confirmed.entries) {
                writeOne(entry, entry.uri)
                if (report.backupRetained) break
            }
            if (!report.backupRetained) {
                val (media, other) = denied.partition { it.uri.authority == MediaStore.AUTHORITY }
                for (chunk in media.chunked(500)) {
                    val sender = runCatching { MediaStore.createWriteRequest(resolver, chunk.map(ReplayGainTagEntry::uri)).intentSender }.getOrNull()
                    val granted = sender != null && request(ReplayGainTagAccess.Media(sender)) == ReplayGainTagGrant.Media
                    if (granted) validAlbums = batch.albumsStillCurrent(confirmed, chunk, refreshed)
                    for (entry in chunk) {
                        writeOne(entry, entry.uri.takeIf { granted }, retry = true)
                        if (report.backupRetained) break
                    }
                    if (report.backupRetained) break
                }
                val documents = other.filter { entry ->
                    entry.uri.scheme == ContentResolver.SCHEME_CONTENT &&
                        runCatching { DocumentsContract.getDocumentId(entry.uri) }.isSuccess
                }
                val byTree = documents.groupBy { entry ->
                    val uri = entry.uri
                    uri.authority to uri.takeIf(DocumentsContract::isTreeUri)?.let(DocumentsContract::getTreeDocumentId)
                }
                for (members in byTree.values) {
                    if (report.backupRetained) break
                    val folder = request(ReplayGainTagAccess.Folder(members.first().uri)) as? ReplayGainTagGrant.Folder
                    if (folder != null) validAlbums = batch.albumsStillCurrent(confirmed, members, refreshed)
                    for (entry in members) {
                        val uri = folder?.let { entry.uri.inReplayGainWriteTree(it.uri) }
                        writeOne(entry, uri, retry = true)
                        if (report.backupRetained) break
                    }
                }
            }
        } finally {
            val stopped = report.backupRetained || !currentCoroutineContext().isActive
            withContext(NonCancellable) {
                batch.finish(confirmed, refreshed)
                playback.value?.refreshMeasuredReplayGain()
                show(ReplayGainTagState.Finished(
                    report.copy(skipped = report.skipped + (total - processed)),
                    stopped = stopped,
                    refreshedTrack = mutableState.value.trackId?.let(refreshed::get),
                ))
            }
        }
    }

    private suspend fun request(request: ReplayGainTagAccess): ReplayGainTagGrant {
        val result = CompletableDeferred<ReplayGainTagGrant>()
        pendingAccess = result
        val current = mutableState.value.status as ReplayGainTagState.Writing
        show(current.copy(awaitingAccess = true))
        return try {
            access.send(request)
            result.await()
        } finally {
            pendingAccess = null
            show(current)
        }
    }
}
