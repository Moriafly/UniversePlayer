package com.moriafly.universeplayer.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState as SystemPlaybackState
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.net.toUri
import com.moriafly.universeplayer.MainActivity
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.artwork.cachedArtwork
import com.moriafly.universeplayer.data.artwork.loadArtwork
import com.moriafly.universeplayer.data.entity.ListeningSession
import com.moriafly.universeplayer.data.entity.ListeningSpan
import com.moriafly.universeplayer.data.entity.TrackRedirect
import com.moriafly.universeplayer.data.equalizer.readEqualizer
import com.moriafly.universeplayer.data.equalizer.LocalConvolutionStore
import com.moriafly.universeplayer.data.library.ListeningRecorder
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.PlaybackPreferences
import com.moriafly.universeplayer.data.playback.TransitionStyle
import com.moriafly.universeplayer.data.playback.putPlaybackRate
import com.moriafly.universeplayer.data.playback.queue.NamedPlaybackQueue
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueue
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueueCatalog
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueueStore
import com.moriafly.universeplayer.data.playback.queue.QueueEntry
import com.moriafly.universeplayer.data.playback.queue.RepeatMode
import com.moriafly.universeplayer.data.playback.queue.ResolvedPlaybackQueue
import com.moriafly.universeplayer.data.playback.queue.StoredPlaybackQueue
import com.moriafly.universeplayer.data.playback.queue.StoredQueueTrack
import com.moriafly.universeplayer.data.playback.queue.suggestAutoplaySong
import com.moriafly.universeplayer.data.playback.ReplayGainCatalog
import com.moriafly.universeplayer.data.playback.ReplayGainCatalogName
import com.moriafly.universeplayer.data.playback.readPlaybackPreferences
import com.moriafly.universeplayer.playback.AudioPlayer
import com.moriafly.universeplayer.playback.ConvolutionSettings
import com.moriafly.universeplayer.playback.CrossfeedSettings
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.EqualizerProfile
import com.moriafly.universeplayer.playback.PlaybackFailure
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.playback.PlaybackRate
import com.moriafly.universeplayer.playback.PlaybackState
import com.moriafly.universeplayer.playback.TrackTransition
import com.moriafly.universeplayer.ui.screen.player.lyrics.LyricsOverlay
import com.moriafly.universeplayer.widget.PlaybackWidgetAction
import com.moriafly.universeplayer.widget.PlaybackWidgets
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class PlaybackService : Service() {
    inner class Connection : Binder() {
        val service: PlaybackService get() = this@PlaybackService
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences by lazy { PlayerStorage.active(this).preferences("playback") }
    private val queueStore by lazy { PlaybackQueueStore(preferences) }
    private val libraryPreferences by lazy { PlayerStorage.active(this).preferences("library_preferences") }
    private val library by lazy { MusicLibraryRepository(PlayerDatabase.getInstance(this)) }
    private val replayGainCatalog by lazy {
        ReplayGainCatalog(PlayerStorage.active(this).preferences(ReplayGainCatalogName))
    }
    private val historyWrites = Channel<HistoryWrite>(Channel.UNLIMITED)
    private val listening = ListeningRecorder { session, span -> historyWrites.trySend(HistoryWrite.Save(session, span)) }
    private val lyricsOverlay by lazy { LyricsOverlay(this, library, scope) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val launchApp by lazy {
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    }

    private lateinit var player: AudioPlayer
    val state get() = player.state

    private lateinit var mediaSession: MediaSession
    private lateinit var externalOutputs: ExternalAudioOutputObserver
    val spectrumLevels get() = player.spectrumLevels

    private val mutableQueue = MutableStateFlow(PlaybackQueue())
    val queue = mutableQueue.asStateFlow()
    private val mutableQueueCatalog = MutableStateFlow(PlaybackQueueCatalog())
    val queueCatalog = mutableQueueCatalog.asStateFlow()
    private val mutableAutoplaySuggestion = MutableStateFlow<QueueEntry?>(null)
    val autoplaySuggestion = mutableAutoplaySuggestion.asStateFlow()

    private var installingQueue = false

    private var nextKey = 0L
    private var originalOrder = emptyList<Long>()
    private var counted = false
    private var foreground = false
    private var widgetStartingForeground = false
    private var pendingWidgetCommands = 0
    private var sleepJob: Job? = null
    private var restoreJob: Job? = null
    private var lastSavedTime = 0L
    private var lastSavedQueue: PlaybackQueue? = null
    private var notifiedKey: Long? = null
    private var displayedPhase: PlaybackPhase? = null
    private var artworkJob: Job? = null
    private var artwork: Bitmap? = null
    private var publishedDuration = 0L
    private var publishedSong: Song? = null
    private var fileBeingEdited: String? = null
    private var loadedUri: String? = null
    private var playbackPreferences = PlaybackPreferences()
    private var resumeWhenVisible = false
    private val unavailableEntries = mutableSetOf<Long>()
    private val unavailableAutoplaySongs = mutableSetOf<UUID>()
    private var librarySongs = emptyList<Song>()
    private var genresBySong = emptyMap<UUID, Set<String>>()

    override fun onCreate() {
        super.onCreate()
        // Finish queued database writes even when the playback service is being released.
        CoroutineScope(Dispatchers.IO).launch {
            val history = PlayerDatabase.getInstance(this@PlaybackService).listeningHistoryDao()
            for (write in historyWrites) {
                when (write) {
                    is HistoryWrite.Save -> runCatching { history.save(write.session, write.span) }.onFailure {
                        Log.w("UniversePlayer", "Unable to save listening history", it)
                    }
                    is HistoryWrite.Checkpoint -> write.finished.complete(Unit)
                }
            }
        }
        player = AudioPlayer(this, ::onTrackTransition)
        playbackPreferences = libraryPreferences.readPlaybackPreferences()
        player.setUsesAudioFocus(!playbackPreferences.allowConcurrentPlayback)
        player.setUsbPcmPreferred(playbackPreferences.preferUsbPcm)
        player.setReplayGain(playbackPreferences.replayGain)
        player.setCrossfeed(playbackPreferences.crossfeed)
        player.setPlaybackRate(playbackPreferences.rate)
        player.setDsdOutput(
            DsdOutput.entries.firstOrNull { it.name == preferences.getString("dsd", null) } ?: DsdOutput.D2P,
        )
        player.setEqualizer(preferences.readEqualizer())
        player.setConvolution(LocalConvolutionStore(this).read().settings)
        mediaSession = MediaSession(this, "UniversePlayer").apply {
            setSessionActivity(launchApp)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = stopPlayback()
                override fun onSeekTo(pos: Long) = seekTo(pos)
                override fun onSkipToNext() = next()
                override fun onSkipToPrevious() = previous()
                override fun onSetPlaybackSpeed(speed: Float) = setMediaPlaybackSpeed(speed)
            })
        }
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.now_playing), NotificationManager.IMPORTANCE_LOW),
        )
        externalOutputs = ExternalAudioOutputObserver(getSystemService(AudioManager::class.java), ::onExternalOutputConnect)
        mutableQueueCatalog.value = queueStore.readCatalog()
        restoreJob = scope.launch { restoreQueue() }
        scope.launch {
            combine(library.observeSongs(), library.observeTrackRedirects()) { songs, redirects ->
                songs to songsByStoredId(songs, redirects)
            }.collect { (catalog, songs) ->
                librarySongs = catalog
                replayGainCatalog.updateLibrary(catalog)
                val current = queue.value
                val entries = current.entries.map { entry ->
                    val refreshed = songs[entry.song.id]
                    if (refreshed != null && refreshed != entry.song) entry.copy(song = refreshed) else entry
                }
                if (entries != current.entries) {
                    val oldSong = current.current?.song
                    val newSong = entries.getOrNull(current.index)?.song
                    val reload = oldSong != null && newSong != null &&
                        (oldSong.id != newSong.id || oldSong.playbackRange != newSong.playbackRange)
                    val position = if (reload) relativePosition() else 0
                    val resume = reload && state.value.canPause
                    if (reload) listening.interrupt(state.value)
                    updateQueue(current.copy(entries = entries))
                    if (reload && newSong != null) {
                        loadSong(newSong, position)
                        if (resume && newSong.uri != fileBeingEdited) player.play()
                    }
                    saveQueue()
                    publishMediaState(state.value)
                }
                refreshMeasuredReplayGain()
            }
        }
        scope.launch {
            library.observeSongGenres().distinctUntilChanged().collect { genres ->
                genresBySong = genres.groupBy({ it.trackId }, { it.name.lowercase(Locale.ROOT) })
                    .mapValues { (_, names) -> names.toSet() }
                updateUpcomingTransition()
            }
        }
        scope.launch {
            player.state.collect { current ->
                if (installingQueue) return@collect
                listening.observe(current)
                val entry = queue.value.current
                if (current.phase == PlaybackPhase.PLAYING && entry != null) {
                    unavailableEntries.clear()
                    if (!counted) {
                        counted = true
                        scope.launch { library.recordPlay(entry.song.id) }
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (current.phase != displayedPhase || notifiedKey != entry?.key || now - lastSavedTime >= 2_000) {
                    saveQueue()
                    lastSavedTime = now
                }
                publishMediaState(current)
                lyricsOverlay.update(entry?.song?.id?.takeIf { current.phase == PlaybackPhase.PLAYING }, relativePosition())
                if (current.phase == PlaybackPhase.ENDED) {
                    listening.finish(current, natural = true)
                    advance(automatic = true)
                }
                if (current.failure == PlaybackFailure.SOURCE &&
                    (playbackPreferences.skipUnavailable || entry?.fromAutoplay == true)
                ) {
                    skipUnavailable()
                }
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = Connection()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val widgetAction = PlaybackWidgetAction.fromIntent(action)
        if (widgetAction != null) {
            runWidgetCommand(widgetAction)
            return START_NOT_STICKY
        }
        when (action) {
            PLAY -> scope.launch {
                restoreJob?.join()
                play()
            }
            PAUSE -> pause()
            PREVIOUS -> previous()
            NEXT -> next()
            STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        externalOutputs.close()
        listening.finish(state.value)
        historyWrites.close()
        scope.cancel()
        lyricsOverlay.reset()
        mediaSession.release()
        player.close()
        PlaybackWidgets.release(this)
        super.onDestroy()
    }

    private fun onExternalOutputConnect(transports: Set<ExternalAudioTransport>) {
        val shouldPause = (playbackPreferences.pauseOnUsbAudioConnect && ExternalAudioTransport.USB in transports) ||
            (playbackPreferences.pauseOnBluetoothAudioConnect && ExternalAudioTransport.BLUETOOTH in transports)
        if (shouldPause) {
            if (state.value.canPause) pause()
        } else if (ExternalAudioTransport.USB in transports) {
            player.onUsbAudioConnected()
        }
    }

    private fun onExternalOutputConnect(transports: Set<ExternalAudioTransport>) {
        val shouldPause = (playbackPreferences.pauseOnUsbAudioConnect && ExternalAudioTransport.USB in transports) ||
            (playbackPreferences.pauseOnBluetoothAudioConnect && ExternalAudioTransport.BLUETOOTH in transports)
        if (shouldPause) {
            if (state.value.canPause) pause()
        } else if (ExternalAudioTransport.USB in transports) {
            player.onUsbAudioConnected()
        }
    }

    private fun runWidgetCommand(action: PlaybackWidgetAction) {
        if (!foreground) {
            enterForeground(song = null)
            widgetStartingForeground = true
        }
        pendingWidgetCommands++
        scope.launch {
            try {
                restoreJob?.join()
                when (action) {
                    PlaybackWidgetAction.PREVIOUS -> previous()
                    PlaybackWidgetAction.TOGGLE -> togglePlayback()
                    PlaybackWidgetAction.NEXT -> next()
                }
            } finally {
                pendingWidgetCommands--
                if (widgetStartingForeground && pendingWidgetCommands == 0) stopForegroundPlayback()
            }
        }
    }

    fun playSongs(songs: List<Song>, selected: Int = 0, shuffle: Boolean = false) {
        if (selected !in songs.indices) return
        restoreJob?.cancel()
        resumeWhenVisible = false
        unavailableEntries.clear()
        unavailableAutoplaySongs.clear()
        val entries = songs.map { QueueEntry(++nextKey, it) }
        originalOrder = entries.map(QueueEntry::key)
        val selectedEntry = entries[selected]
        val order = if (shuffle) listOf(selectedEntry) + entries.filter { it != selectedEntry }.shuffled() else entries
        updateQueue(queue.value.copy(entries = order, shuffled = shuffle))
        select(if (shuffle) 0 else selected, autoplay = true)
    }

    fun enqueue(song: Song, next: Boolean) = enqueue(listOf(song), next)

    fun enqueue(songs: List<Song>, next: Boolean) {
        if (songs.isEmpty()) return
        restoreJob?.cancel()
        val current = queue.value
        val index = if (next) current.index + 1 else current.entries.size
        val added = songs.map { QueueEntry(++nextKey, it) }
        val entries = current.entries.toMutableList().apply { addAll(index, added) }
        originalOrder = originalOrder.toMutableList().apply {
            val originalIndex = if (next) indexOf(current.current?.key) + 1 else size
            addAll(originalIndex, added.map(QueueEntry::key))
        }
        updateQueue(current.copy(entries = entries))
        if (current.current == null) select(0, autoplay = false)
        saveQueue()
    }

    fun toggleShuffle() {
        val current = queue.value
        setQueueMode(current, current.repeat, shuffled = !current.shuffled)
    }

    fun cycleRepeat() {
        val current = queue.value
        val repeat = RepeatMode.entries[(current.repeat.ordinal + 1) % RepeatMode.entries.size]
        setQueueMode(current, repeat, current.shuffled)
    }

    private fun setQueueMode(current: PlaybackQueue, repeat: RepeatMode, shuffled: Boolean) {
        val entries = when {
            shuffled == current.shuffled -> current.entries
            shuffled -> current.entries.take(current.index + 1) + current.entries.drop(current.index + 1).shuffled()
            else -> {
                val byKey = current.entries.associateBy(QueueEntry::key)
                originalOrder.mapNotNull(byKey::get)
            }
        }
        updateQueue(current.copy(
            entries = entries,
            index = entries.indexOfFirst { it.key == current.current?.key },
            repeat = repeat,
            shuffled = shuffled,
            loopAll = if (repeat == RepeatMode.ONE) current.loopAll else repeat == RepeatMode.ALL,
        ))
        saveQueue()
    }

    fun moveEntry(from: Int, to: Int) {
        val current = queue.value
        if (from == current.index || to == current.index || from !in current.entries.indices || to !in current.entries.indices) return
        val entries = current.entries.toMutableList().apply { add(to, removeAt(from)) }
        updateQueue(current.copy(entries = entries, index = entries.indexOf(current.current)))
        if (!current.shuffled) originalOrder = entries.map(QueueEntry::key)
        saveQueue()
    }

    fun removeEntry(index: Int) {
        val current = queue.value
        if (index == current.index || index !in current.entries.indices) return
        originalOrder = originalOrder - current.entries[index].key
        val entries = current.entries.toMutableList().apply { removeAt(index) }
        updateQueue(current.copy(entries = entries, index = entries.indexOf(current.current)))
        saveQueue()
    }

    fun clearUpcoming() {
        val current = queue.value
        val entries = current.entries.take(current.index + 1)
        val remaining = entries.map(QueueEntry::key).toSet()
        originalOrder = originalOrder.filter { it in remaining }
        updateQueue(current.copy(entries = entries))
        saveQueue()
    }

    fun clearQueueHistory() {
        val current = queue.value
        if (current.index <= 0) return
        val entries = current.entries.drop(current.index)
        val remaining = entries.mapTo(mutableSetOf(), QueueEntry::key)
        originalOrder = originalOrder.filter(remaining::contains)
        updateQueue(current.copy(entries = entries, index = 0))
        saveQueue()
    }

    fun select(index: Int, autoplay: Boolean = true, relativePosition: Long = 0) =
        select(queue.value, index, autoplay, relativePosition)

    private fun select(current: PlaybackQueue, index: Int, autoplay: Boolean = true, relativePosition: Long = 0) {
        val entry = current.entries.getOrNull(index) ?: return
        val song = entry.song
        listening.finish(state.value)
        counted = false
        updateQueue(current.copy(index = index))
        loadSong(song, relativePosition)
        listening.start(song, relativePosition, state.value)
        saveQueue()
        if (autoplay) play()
    }

    private fun isPlaying(): Boolean =
        state.value.phase == PlaybackPhase.PLAYING || state.value.phase == PlaybackPhase.PREPARING

    fun togglePlayback() {
        if (state.value.canPause) pause() else play()
    }

    fun play() {
        val song = queue.value.current?.song ?: return
        if (song.uri == fileBeingEdited) return
        if (loadedUri != song.uri && !isPlaying()) loadSong(song, relativePosition())
        resumeWhenVisible = false
        if (!foreground || widgetStartingForeground) {
            unavailableEntries.clear()
            unavailableAutoplaySongs.clear()
            updateUpcomingTransition()
            if (!foreground) startService(Intent(this, PlaybackService::class.java))
            enterForeground(song)
        }
        widgetStartingForeground = false
        if (state.value.phase == PlaybackPhase.ENDED) {
            player.seekTo(song.startPositionMillis)
            listening.start(song, 0L, state.value)
            counted = false
        }
        player.play()
    }

    private fun loadSong(song: Song, relativePosition: Long) {
        val end = if (song.durationMillis > 0) song.startPositionMillis + song.durationMillis else 0
        val measured = replayGainCatalog.adjustment(song)
        player.load(song.uri.toUri(), song.startPositionMillis + relativePosition, end, song.playbackRange, measured)
        loadedUri = song.uri
    }

    fun refreshMeasuredReplayGain() {
        player.setMeasuredReplayGain(queue.value.current?.song?.let(replayGainCatalog::adjustment))
        updateUpcomingTransition()
    }

    suspend fun <T> editAudioFile(uri: String, edit: suspend () -> T): T {
        check(fileBeingEdited == null)
        fileBeingEdited = uri
        updateUpcomingTransition()
        try {
            if (queue.value.current?.song?.uri == uri) {
                listening.interrupt(state.value)
                player.releaseInput()
            }
            return edit()
        } finally {
            fileBeingEdited = null
            updateUpcomingTransition()
        }
    }

    fun pause() {
        resumeWhenVisible = false
        listening.interrupt(state.value)
        player.pause()
        saveQueue()
    }

    fun seekTo(positionMillis: Long) {
        val song = queue.value.current?.song ?: return
        val target = positionMillis.coerceAtLeast(0L)
        listening.interrupt(state.value, seekForwardMillis = target - relativePosition())
        player.seekTo(song.startPositionMillis + target)
        saveQueue()
    }

    fun next() = advance(automatic = false)

    fun previous() {
        val current = queue.value
        if (current.index <= 0 || (playbackPreferences.restartOnPrevious && relativePosition() > 3_000)) {
            seekTo(0)
        } else {
            select(current.index - 1)
        }
    }

    private fun advance(automatic: Boolean) {
        val current = queue.value
        if (current.current == null) return
        if (automatic && current.sleepTimerExpired()) {
            stopForegroundPlayback()
            return
        }
        val index = current.nextIndex(automatic)
        if (index != null) {
            select(index)
        } else if (automatic && !playAutoplaySuggestion()) {
            stopForegroundPlayback()
        }
    }

    fun playAutoplaySuggestion(key: Long? = null): Boolean {
        val entry = mutableAutoplaySuggestion.value ?: return false
        val current = queue.value
        if (current.sleepTimerExpired() || (key != null && key != entry.key)) return false
        val extended = appendAutoplayEntry(current, entry)
        select(extended, extended.index)
        return true
    }

    private fun appendAutoplayEntry(current: PlaybackQueue, entry: QueueEntry): PlaybackQueue {
        // Bound the automatic history while keeping every user-added queue entry.
        val autoplayHistory = current.entries.filter(QueueEntry::fromAutoplay)
        val expiredKeys = autoplayHistory.dropLast(40).mapTo(mutableSetOf(), QueueEntry::key)
        val retained = current.entries.filterNot { it.key in expiredKeys }
        originalOrder = originalOrder.filterNot(expiredKeys::contains) + entry.key
        return current.copy(entries = retained + entry, index = retained.size)
    }

    private fun PlaybackQueue.sleepTimerExpired(): Boolean =
        sleepUntil?.let { it <= SystemClock.elapsedRealtime() } == true

    private fun updateQueue(value: PlaybackQueue) {
        mutableQueue.value = value
        updateUpcomingTransition()
    }

    private fun transitionAfter(current: PlaybackQueue): TrackTransition? {
        val outgoing = current.current?.song ?: return null
        val entry = nextAutomaticEntry(current) ?: return null
        val incoming = entry.song
        if (entry.key == current.current?.key || incoming.uri == fileBeingEdited) return null
        val outgoingRange = outgoing.playbackRange
        val incomingRange = incoming.playbackRange
        if (outgoing.startPositionMillis != 0L && outgoingRange == null ||
            incoming.startPositionMillis != 0L && incomingRange == null
        ) return null
        val smartMix = playbackPreferences.transitionStyle == TransitionStyle.SMART_MIX
        val allowCrossfade = outgoingRange == null && incomingRange == null &&
            !(smartMix && !current.shuffled && outgoing.precedesOnAlbum(incoming))
        val overlapMillis = when {
            playbackPreferences.transitionsEnabled && allowCrossfade && smartMix -> 6_000L
            playbackPreferences.transitionsEnabled && allowCrossfade -> playbackPreferences.crossfadeSeconds * 1_000L
            playbackPreferences.gaplessPlayback -> 0L
            else -> return null
        }
        return TrackTransition(
            key = entry.key,
            uri = incoming.uri.toUri(),
            overlapMillis = overlapMillis,
            adaptive = smartMix && overlapMillis > 0,
            range = incomingRange,
            measuredReplayGain = replayGainCatalog.adjustment(incoming),
        )
    }

    private fun Song.precedesOnAlbum(next: Song): Boolean {
        if (albumId == null || albumId != next.albumId || trackNumber <= 0) {
            return false
        }
        val sameDisc = discNumber == next.discNumber && next.trackNumber == trackNumber + 1
        val nextDisc = next.discNumber == discNumber + 1 && next.trackNumber == 1
        return sameDisc || nextDisc
    }

    private fun updateUpcomingTransition() {
        val current = queue.value
        val song = current.current?.song?.takeIf {
            playbackPreferences.localAutoplay && current.nextIndex(automatic = true) == null
        }?.let {
            suggestAutoplaySong(
                it,
                current.entries.takeLast(12),
                librarySongs,
                genresBySong,
                unavailableAutoplaySongs,
                fileBeingEdited,
            )
        }
        mutableAutoplaySuggestion.value = song?.let {
            val previous = mutableAutoplaySuggestion.value
            if (previous?.song?.id == it.id) previous.copy(song = it) else QueueEntry(++nextKey, it, fromAutoplay = true)
        }
        player.setUpcomingTransition(transitionAfter(current))
    }

    private fun nextAutomaticEntry(current: PlaybackQueue): QueueEntry? =
        current.nextIndex(automatic = true)?.let(current.entries::get) ?: mutableAutoplaySuggestion.value

    private fun onTrackTransition(target: TrackTransition): Boolean {
        val current = queue.value
        if (current.sleepTimerExpired() || transitionAfter(current) != target) {
            return false
        }
        val entry = nextAutomaticEntry(current) ?: return false
        listening.finish(state.value, natural = true)
        listening.start(entry.song, 0L, state.value)
        counted = false
        loadedUri = entry.song.uri
        val index = current.nextIndex(automatic = true)
        updateQueue(if (index == null) appendAutoplayEntry(current, entry) else current.copy(index = index))
        return true
    }

    private fun skipUnavailable() {
        val current = queue.value
        val entry = current.current ?: return
        unavailableEntries += entry.key
        unavailableAutoplaySongs += entry.song.id
        if (current.sleepTimerExpired()) {
            stopForegroundPlayback()
            return
        }
        val indices = current.entries.indices
        val following = (current.index + 1..indices.last).firstOrNull {
            current.entries[it].key !in unavailableEntries
        }
        val wrapped = if (following == null && current.repeat == RepeatMode.ALL) {
            (0 until current.index).firstOrNull { current.entries[it].key !in unavailableEntries }
        } else null
        val next = following ?: wrapped
        if (next != null) {
            select(next)
        } else {
            updateUpcomingTransition()
            if (!entry.fromAutoplay || !playAutoplaySuggestion()) stopForegroundPlayback()
        }
    }

    fun setPlaybackPreferences(value: PlaybackPreferences) {
        playbackPreferences = value
        if (!value.resumeOnLaunch) resumeWhenVisible = false
        player.setUsesAudioFocus(!value.allowConcurrentPlayback)
        player.setUsbPcmPreferred(value.preferUsbPcm)
        player.setReplayGain(value.replayGain)
        player.setCrossfeed(value.crossfeed)
        player.setPlaybackRate(value.rate)
        updateUpcomingTransition()
    }

    private fun setMediaPlaybackSpeed(speed: Float) {
        if (!speed.isFinite() || speed <= 0 || !state.value.supportsRateAdjustment) {
            return
        }
        val bounds = PlaybackRate.SPEED_RANGE
        val percent = (speed * 100f).coerceIn(bounds.first.toFloat(), bounds.last.toFloat()).roundToInt()
        val rate = playbackPreferences.rate.copy(speedPercent = percent)
        setPlaybackPreferences(playbackPreferences.copy(rate = rate))
        libraryPreferences.edit().putPlaybackRate(rate).apply()
    }

    suspend fun resumeSavedPlayback() {
        restoreJob?.join()
        if (resumeWhenVisible && playbackPreferences.resumeOnLaunch) play()
    }

    fun checkpointPlayback() {
        listening.observe(state.value)
        listening.flush()
        saveQueue()
    }

    suspend fun checkpointForBackup() {
        checkpointPlayback()
        val finished = CompletableDeferred<Unit>()
        if (historyWrites.trySend(HistoryWrite.Checkpoint(finished)).isSuccess) finished.await()
    }

    private sealed interface HistoryWrite {
        data class Save(val session: ListeningSession, val span: ListeningSpan?) : HistoryWrite
        data class Checkpoint(val finished: CompletableDeferred<Unit>) : HistoryWrite
    }

    private fun stopPlayback() {
        resumeWhenVisible = false
        listening.interrupt(state.value)
        player.pauseAndReleaseUsbOutput()
        saveQueue()
        stopForegroundPlayback()
    }

    private fun stopForegroundPlayback() {
        if (!foreground) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        mediaSession.isActive = false
        foreground = false
        widgetStartingForeground = false
        stopSelf()
    }

    private fun enterForeground(song: Song?) {
        if (song != null) mediaSession.isActive = true
        val notification = if (song != null) mediaNotification(song) else Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_song)
            .setContentTitle(getString(R.string.now_playing))
            .setContentIntent(launchApp)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
            .build()
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        foreground = true
    }

    fun setDsdOutput(output: DsdOutput) {
        player.setDsdOutput(output)
        preferences.edit().putString("dsd", output.name).apply()
    }

    fun setEqualizer(profile: EqualizerProfile) = player.setEqualizer(profile)

    fun setConvolution(settings: ConvolutionSettings) = player.setConvolution(settings)

    fun setCrossfeed(settings: CrossfeedSettings) {
        playbackPreferences = playbackPreferences.copy(crossfeed = settings)
        player.setCrossfeed(settings)
    }

    fun refreshLyricsOverlay() {
        lyricsOverlay.reset()
        val song = queue.value.current?.song
        if (state.value.phase == PlaybackPhase.PLAYING) lyricsOverlay.update(song?.id, relativePosition())
    }

    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        val duration = minutes?.let { it * 60_000L }
        mutableQueue.value = queue.value.copy(sleepUntil = duration?.let { SystemClock.elapsedRealtime() + it })
        if (duration != null) {
            sleepJob = scope.launch {
                delay(duration)
                pause()
                mutableQueue.value = queue.value.copy(sleepUntil = null)
            }
        }
    }

    private fun relativePosition(): Long =
        (state.value.positionMillis - (queue.value.current?.song?.startPositionMillis ?: 0)).coerceAtLeast(0)

    private fun checkpointQueue(includeEntries: Boolean = true): StoredPlaybackQueue {
        val current = queue.value
        return StoredPlaybackQueue(
            entries = if (includeEntries) {
                current.entries.map { StoredQueueTrack(it.key, it.song.id, it.fromAutoplay) }
            } else emptyList(),
            originalOrder = originalOrder,
            selectedKey = current.current?.key ?: -1,
            repeat = current.repeat,
            shuffled = current.shuffled,
            loopAll = current.loopAll,
            positionMillis = if (state.value.phase == PlaybackPhase.ENDED) 0 else relativePosition(),
            wasPlaying = resumeWhenVisible || isPlaying(),
        )
    }

    private fun saveQueue() {
        val current = queue.value
        if (installingQueue || current.current == null) return
        val changed = current !== lastSavedQueue
        queueStore.saveActive(checkpointQueue(includeEntries = changed), includeEntries = changed)
        lastSavedQueue = current
    }

    private suspend fun restoreQueue() {
        val stored = queueStore.readActive()
        val restored = if (stored.entries.isEmpty()) null else stored.resolve(readSongsForQueues())
        if (restored == null || restored.queue.entries.isEmpty()) {
            PlaybackWidgets.publish(this, null, canPause = false, artwork = null)
        } else {
            installResolvedQueue(restored, resumeOnLaunch = restored.wasPlaying && playbackPreferences.resumeOnLaunch)
        }
        saveQueue()
    }

    suspend fun previewQueue(id: UUID?): ResolvedPlaybackQueue? {
        restoreJob?.join()
        val songs = readSongsForQueues()
        val catalog = queueCatalog.value
        if (!catalog.contains(id)) return null
        val saved = if (catalog.activeId == id) storedActiveQueue() else queueStore.readInactive(id)
        return saved.resolve(songs)
    }

    suspend fun switchSavedQueue(id: UUID?, autoplay: Boolean): Boolean {
        restoreJob?.join()
        val songs = readSongsForQueues()
        val catalog = queueCatalog.value
        if (!catalog.contains(id)) return false
        if (catalog.activeId == id) {
            if (autoplay) play()
            return true
        }
        val saved = queueStore.readInactive(id)
        val target = saved.resolve(songs)
        if (saved.entries.isNotEmpty() && target.queue.current == null) return false
        if (autoplay && target.queue.current == null) return false
        switchToQueue(catalog.copy(activeId = id), target, autoplay)
        return true
    }

    suspend fun saveCurrentAsQueue(name: String): Boolean {
        restoreJob?.join()
        if (queue.value.current == null || name.isBlank()) return false
        val current = queueCatalog.value
        val named = NamedPlaybackQueue(UUID.randomUUID(), name.trim())
        val updated = current.copy(activeId = named.id, named = current.named + named)
        val checkpoint = checkpointQueue()
        queueStore.switchActive(current.activeId, checkpoint, updated, checkpoint)
        mutableQueueCatalog.value = updated
        lastSavedQueue = queue.value
        return true
    }

    suspend fun playInNewQueue(name: String, songs: List<Song>, index: Int): Boolean {
        restoreJob?.join()
        if (index !in songs.indices || name.isBlank()) return false
        val current = queueCatalog.value
        val named = NamedPlaybackQueue(UUID.randomUUID(), name.trim())
        val entries = songs.map { song -> QueueEntry(++nextKey, song) }
        val target = ResolvedPlaybackQueue(
            queue = PlaybackQueue(entries, index, repeat = queue.value.repeat, loopAll = queue.value.loopAll),
            originalOrder = entries.map(QueueEntry::key),
            positionMillis = 0,
            wasPlaying = false,
            missingCount = 0,
        )
        switchToQueue(current.copy(activeId = named.id, named = current.named + named), target, autoplay = true)
        return true
    }

    fun addToSavedQueue(id: UUID, song: Song) {
        val catalog = queueCatalog.value
        if (!catalog.contains(id)) return
        if (catalog.activeId == id) enqueue(song, next = false)
        else queueStore.saveInactive(id, queueStore.readInactive(id).withAppendedSong(song))
    }

    fun renameSavedQueue(id: UUID, name: String) {
        val catalog = queueCatalog.value
        if (name.isBlank() || !catalog.contains(id)) return
        val updated = catalog.copy(named = catalog.named.map { if (it.id == id) it.copy(name = name.trim()) else it })
        queueStore.saveCatalog(updated)
        mutableQueueCatalog.value = updated
    }

    suspend fun deleteSavedQueue(id: UUID): Boolean {
        restoreJob?.join()
        val songs = readSongsForQueues()
        val catalog = queueCatalog.value
        if (!catalog.contains(id)) return false
        val retained = catalog.named.filterNot { it.id == id }
        if (catalog.activeId == id) {
            val stored = queueStore.readInactive(null)
            val fallback = stored.resolve(songs)
            switchToQueue(
                PlaybackQueueCatalog(named = retained),
                fallback,
                autoplay = false,
                deletedId = id,
                retainedSnapshot = stored.takeIf { fallback.queue.current == null && stored.entries.isNotEmpty() },
            )
        } else {
            val updated = catalog.copy(named = retained)
            queueStore.saveCatalog(updated, deletedId = id)
            mutableQueueCatalog.value = updated
        }
        return true
    }

    private suspend fun readSongsForQueues(): Map<UUID, Song> =
        combine(library.observeSongs(), library.observeTrackRedirects(), ::songsByStoredId).first()

    private fun storedActiveQueue(): StoredPlaybackQueue =
        if (queue.value.current == null) queueStore.readActive() else checkpointQueue()

    private fun switchToQueue(
        catalog: PlaybackQueueCatalog,
        resolved: ResolvedPlaybackQueue,
        autoplay: Boolean,
        deletedId: UUID? = null,
        retainedSnapshot: StoredPlaybackQueue? = null,
    ) {
        val outgoing = storedActiveQueue()
        val previousId = queueCatalog.value.activeId
        installResolvedQueue(resolved, resumeOnLaunch = false)
        val incoming = (retainedSnapshot ?: checkpointQueue()).copy(wasPlaying = autoplay)
        queueStore.switchActive(previousId, outgoing, catalog, incoming, deletedId)
        lastSavedQueue = queue.value
        mutableQueueCatalog.value = catalog
        if (autoplay) play()
    }

    private fun installResolvedQueue(resolved: ResolvedPlaybackQueue, resumeOnLaunch: Boolean) {
        installingQueue = true
        try {
            listening.finish(state.value)
            val next = resolved.queue.copy(sleepUntil = queue.value.sleepUntil)
            originalOrder = resolved.originalOrder
            nextKey = maxOf(nextKey, next.entries.maxOfOrNull(QueueEntry::key) ?: 0)
            unavailableEntries.clear()
            unavailableAutoplaySongs.clear()
            mutableAutoplaySuggestion.value = null
            counted = false
            resumeWhenVisible = resumeOnLaunch
            updateQueue(next)
            val selected = next.current
            if (selected != null) {
                val position = if (playbackPreferences.restorePosition) resolved.positionMillis else 0
                loadSong(selected.song, position)
                listening.start(selected.song, position, state.value)
            } else {
                loadedUri = null
                player.unload()
                artworkJob?.cancel()
                artwork = null
                notifiedKey = null
                publishedSong = null
                mediaSession.setMetadata(null)
                mediaSession.setPlaybackState(null)
                PlaybackWidgets.publish(this, null, canPause = false, artwork = null)
                stopForegroundPlayback()
            }
            lyricsOverlay.reset()
        } finally {
            installingQueue = false
        }
        publishMediaState(state.value)
    }

    private fun publishMediaState(current: PlaybackState) {
        val entry = queue.value.current ?: return
        val song = entry.song
        val changedEntry = notifiedKey != entry.key || publishedSong != song
        publishedSong = song
        val duration = song.durationMillis.takeIf { it > 0 } ?: current.durationMillis
        if (changedEntry) {
            artworkJob?.cancel()
            artwork = cachedArtwork(song, 320)
            if (artwork == null) artworkJob = scope.launch {
                val image = loadArtwork(this@PlaybackService, song, 320)
                val latest = queue.value.current
                if (image != null && latest == entry) {
                    artwork = image
                    publishMetadata(song, publishedDuration)
                    PlaybackWidgets.publish(this@PlaybackService, song, state.value.canPause, image)
                    if (foreground && !widgetStartingForeground) notifications.notify(NOTIFICATION_ID, mediaNotification(song))
                }
            }
        }
        if (changedEntry || duration != publishedDuration) {
            publishedDuration = duration
            publishMetadata(song, duration)
        }
        val systemState = when (current.phase) {
            PlaybackPhase.PLAYING -> SystemPlaybackState.STATE_PLAYING
            PlaybackPhase.PREPARING, PlaybackPhase.WAITING_FOR_AUDIO_FOCUS -> SystemPlaybackState.STATE_BUFFERING
            PlaybackPhase.ENDED -> SystemPlaybackState.STATE_STOPPED
            PlaybackPhase.FAILED -> SystemPlaybackState.STATE_ERROR
            else -> SystemPlaybackState.STATE_PAUSED
        }
        val transportActions = SystemPlaybackState.ACTION_PLAY or SystemPlaybackState.ACTION_PAUSE or
            SystemPlaybackState.ACTION_PLAY_PAUSE or SystemPlaybackState.ACTION_SKIP_TO_NEXT or
            SystemPlaybackState.ACTION_SKIP_TO_PREVIOUS or SystemPlaybackState.ACTION_SEEK_TO or
            SystemPlaybackState.ACTION_STOP
        val actions = if (current.supportsRateAdjustment) transportActions or SystemPlaybackState.ACTION_SET_PLAYBACK_SPEED
        else transportActions
        mediaSession.setPlaybackState(SystemPlaybackState.Builder()
            .setActions(actions)
            .setState(systemState, relativePosition(), if (current.phase == PlaybackPhase.PLAYING) current.playbackSpeed else 0f)
            .build())
        if (foreground && !widgetStartingForeground && (changedEntry || displayedPhase != current.phase)) {
            notifications.notify(NOTIFICATION_ID, mediaNotification(song))
        }
        if (changedEntry || displayedPhase != current.phase) {
            PlaybackWidgets.publish(this, song, current.canPause, artwork)
        }
        notifiedKey = entry.key
        displayedPhase = current.phase
    }

    private fun publishMetadata(song: Song, duration: Long) {
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, song.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
        artwork?.let { metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        mediaSession.setMetadata(metadata.build())
    }

    private fun mediaNotification(song: Song): Notification {
        val canPause = state.value.canPause
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_song)
            .setLargeIcon(artwork)
            .setContentTitle(song.title)
            .setContentText(song.artist)
            .setContentIntent(launchApp)
            .setDeleteIntent(command(STOP))
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_previous), getString(R.string.previous), command(PREVIOUS),
            ).build())
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, if (canPause) R.drawable.ic_pause else R.drawable.ic_play),
                getString(if (canPause) R.string.pause else R.string.play),
                command(if (canPause) PAUSE else PLAY),
            ).build())
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_next), getString(R.string.next), command(NEXT),
            ).build())
            .setStyle(Notification.MediaStyle().setMediaSession(mediaSession.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun command(action: String): PendingIntent = PendingIntent.getService(
        this, 0, Intent(this, PlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val CHANNEL = "playback"
        const val NOTIFICATION_ID = 1
        const val PREVIOUS = "playback.previous"
        const val NEXT = "playback.next"
        const val PLAY = "playback.play"
        const val PAUSE = "playback.pause"
        const val STOP = "playback.stop"
    }
}

private fun songsByStoredId(songs: List<Song>, redirects: List<TrackRedirect>): Map<UUID, Song> {
    val byId = songs.associateByTo(mutableMapOf(), Song::id)
    for (redirect in redirects) {
        byId[redirect.trackId]?.let { byId[redirect.oldTrackId] = it }
    }
    return byId
}
