package com.moriafly.universeplayer.ui.main

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.net.Uri
import android.os.IBinder
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.backup.LocalLibraryBackup
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.library.CoverEdit
import com.moriafly.universeplayer.data.library.EditableTag
import com.moriafly.universeplayer.data.library.ImportResult
import com.moriafly.universeplayer.data.library.ListeningRange
import com.moriafly.universeplayer.data.library.LocalMusicImport
import com.moriafly.universeplayer.data.library.LocalPlaylistFiles
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.OriginalAudioBackupRetained
import com.moriafly.universeplayer.data.library.PlaylistFolderSync
import com.moriafly.universeplayer.data.library.PlaylistSyncReport
import com.moriafly.universeplayer.data.library.SmartPlaylistRules
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.library.TagWriteAccessRequired
import com.moriafly.universeplayer.data.library.TrackTagEditor
import com.moriafly.universeplayer.data.library.buildListeningReport
import com.moriafly.universeplayer.data.lyrics.DEFAULT_LYRIC_SIZE
import com.moriafly.universeplayer.data.lyrics.putLyricsDisplayPreferences
import com.moriafly.universeplayer.data.lyrics.readLyricsDisplayPreferences
import com.moriafly.universeplayer.data.playback.LibraryAudioPreloader
import com.moriafly.universeplayer.data.playback.PLAYBACK_PITCH_KEY
import com.moriafly.universeplayer.data.playback.PLAYBACK_SPEED_KEY
import com.moriafly.universeplayer.data.playback.RecentAudioRepository
import com.moriafly.universeplayer.data.playback.ReplayGainCatalogName
import com.moriafly.universeplayer.data.playback.ReplayGainScanState
import com.moriafly.universeplayer.data.playback.ReplayGainTagBatch
import com.moriafly.universeplayer.data.playback.putCrossfeedSettings
import com.moriafly.universeplayer.data.playback.putPlaybackPreferences
import com.moriafly.universeplayer.data.playback.readPlaybackPreferences
import com.moriafly.universeplayer.data.playback.readPlaybackRate
import com.moriafly.universeplayer.data.playback.scanReplayGain
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.data.settings.AudioPreloadKey
import com.moriafly.universeplayer.data.settings.SpectrumColor
import com.moriafly.universeplayer.data.settings.SpectrumColorKey
import com.moriafly.universeplayer.data.settings.SpectrumStyle
import com.moriafly.universeplayer.data.settings.SpectrumStyleKey
import com.moriafly.universeplayer.data.settings.WaveformHeight
import com.moriafly.universeplayer.data.settings.WaveformHeightKey
import com.moriafly.universeplayer.data.settings.WaveformProgressKey
import com.moriafly.universeplayer.data.settings.PlayerBackgroundMode
import com.moriafly.universeplayer.data.settings.SongSort
import com.moriafly.universeplayer.data.settings.ThemeMode
import com.moriafly.universeplayer.data.settings.playerBackgroundSpeeds
import com.moriafly.universeplayer.playback.CrossfeedSettings
import com.moriafly.universeplayer.playback.PlaybackRate
import com.moriafly.universeplayer.playback.ReplayGainAdjustment
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.screen.settings.BackupUiState
import com.moriafly.universeplayer.ui.screen.settings.PlaylistSyncUiState
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagWork
import com.moriafly.universeplayer.ui.screen.tracktags.TagAccessRequest
import com.moriafly.universeplayer.ui.screen.tracktags.TagEditorUiState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PlayerViewModel(private val application: Application) : AndroidViewModel(application) {
    private val library = MusicLibraryRepository(PlayerDatabase.getInstance(application))
    private val audioPreloader = LibraryAudioPreloader(
        context = application,
        library = library,
        scope = viewModelScope,
    )
    val audioPreload = audioPreloader.state
    private val mutableReplayGainScan = MutableStateFlow<ReplayGainScanState>(ReplayGainScanState.Idle)
    val replayGainScan = mutableReplayGainScan.asStateFlow()
    private var replayGainJob: Job? = null
    private val backup = LocalLibraryBackup(application)
    private val mutableBackup = MutableStateFlow(BackupUiState(canReturn = PlayerStorage.previous(application) != null))
    val backupState = mutableBackup.asStateFlow()
    val filesToReconnect = library.observeFilesToReconnect()
    private val restartLibrary = Channel<Unit>(Channel.BUFFERED)
    val libraryRestarts = restartLibrary.receiveAsFlow()
    private val listeningHistory = PlayerDatabase.getInstance(application).listeningHistoryDao()
    private val importer = LocalMusicImport(application, library)
    private val playlistFiles = LocalPlaylistFiles(application, library, importer)
    private val playlistFolderSync = PlaylistFolderSync(application, library, playlistFiles)
    private val tagWriter = TrackTagEditor(application)
    private val settings = PlayerStorage.active(application).preferences("library_preferences")
    private val mutableService = MutableStateFlow<PlaybackService?>(null)
    val service = mutableService.asStateFlow()
    val replayGainTags = ReplayGainTagWork(
        resolver = application.contentResolver,
        scope = viewModelScope,
        batch = ReplayGainTagBatch(
            application, PlayerStorage.active(application).preferences(ReplayGainCatalogName), library, importer, tagWriter,
        ),
        songs = library.observeSongs(),
        playback = service,
    )
    private val mutableAnalyzedTrack = MutableStateFlow<Song?>(null)
    val analyzedTrack = mutableAnalyzedTrack.asStateFlow()

    val uiState = combine(
        library.observeSongs(),
        library.observePlaylists(),
        library.observePlaylistEntries(),
        library.observeGenres(),
        PlayerUiState::Success,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState.Loading)

    fun observeListeningReport(range: ListeningRange) = combine(
        listeningHistory.observe(range.from, range.until),
        library.observeSongs(),
        listeningHistory.observeArtists(),
    ) { spans, songs, artists ->
        buildListeningReport(range, spans, songs, artists)
    }.flowOn(Dispatchers.Default)

    private val mutablePreferences = MutableStateFlow(
        LibraryPreferences(
            theme = ThemeMode.entries.firstOrNull { it.name == settings.getString("theme", null) } ?: ThemeMode.SYSTEM,
            sort = SongSort.entries.firstOrNull { it.name == settings.getString("sort", null) } ?: SongSort.TITLE,
            descending = settings.getBoolean("descending", false),
            lyricSize = settings.getInt("lyric_size", DEFAULT_LYRIC_SIZE),
            keepLyricsAwake = settings.getBoolean("keep_lyrics_awake", false),
            floatingLyrics = settings.getBoolean("lyrics_overlay", false),
            playback = settings.readPlaybackPreferences(),
            lyricsDisplay = settings.readLyricsDisplayPreferences(),
            playerBackground = PlayerBackgroundMode.entries.firstOrNull {
                it.name == settings.getString("player_background", null)
            } ?: PlayerBackgroundMode.WHILE_PLAYING,
            playerBackgroundSpeed = settings.getInt("player_background_speed", 100)
                .takeIf { it in playerBackgroundSpeeds } ?: 100,
            waveformProgress = settings.getBoolean(WaveformProgressKey, false),
            waveformHeight = WaveformHeight.entries.firstOrNull { it.name == settings.getString(WaveformHeightKey, null) }
                ?: WaveformHeight.TALL,
            spectrumStyle = SpectrumStyle.entries.firstOrNull { it.name == settings.getString(SpectrumStyleKey, null) }
                ?: SpectrumStyle.OFF,
            spectrumColor = SpectrumColor.entries.firstOrNull { it.name == settings.getString(SpectrumColorKey, null) }
                ?: SpectrumColor.WHITE,
            audioPreloadAfterScan = settings.getBoolean(AudioPreloadKey, false),
        ),
    )
    val preferences = mutablePreferences.asStateFlow()
    private val mutablePlaylistSync = MutableStateFlow(
        PlaylistSyncUiState(
            folder = settings.getString("playlist_sync_tree", null)?.toUri(),
            folderName = settings.getString("playlist_sync_folder_name", null),
            automatic = settings.getBoolean("playlist_sync_automatic", false),
        ),
    )
    val playlistSync = mutablePlaylistSync.asStateFlow()
    private val playbackRateListener = SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
        if (key == PLAYBACK_SPEED_KEY || key == PLAYBACK_PITCH_KEY) {
            val current = mutablePreferences.value
            mutablePreferences.value = current.copy(playback = current.playback.copy(rate = store.readPlaybackRate()))
        }
    }

    private val mutableImporting = MutableStateFlow(false)
    val importing = mutableImporting.asStateFlow()
    private val events = Channel<LibraryEvent>(Channel.BUFFERED)
    val messages = events.receiveAsFlow()

    private val mutableTagEditor = MutableStateFlow<TagEditorUiState?>(null)
    val tagEditor = mutableTagEditor.asStateFlow()
    private val tagAccess = Channel<TagAccessRequest>(Channel.BUFFERED)
    val tagAccessRequests = tagAccess.receiveAsFlow()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            mutableService.value = (binder as PlaybackService.Connection).service
        }

        override fun onServiceDisconnected(name: ComponentName) {
            mutableService.value = null
        }
    }
    private val bound = application.bindService(
        Intent(application, PlaybackService::class.java), connection, Context.BIND_AUTO_CREATE,
    )

    init {
        settings.registerOnSharedPreferenceChangeListener(playbackRateListener)
        viewModelScope.launch {
            if (!settings.getBoolean("migrated_recent", false)) {
                val previous = RecentAudioRepository.get(application)
                if (previous != null) importer.files(listOf(previous.uri.toUri()))
                settings.edit().putBoolean("migrated_recent", true).apply()
            }
            importer.reconcileFileAliases()
        }
    }

    fun keepAccess(uri: Uri): Boolean = runCatching { importer.keepReadAccess(uri) }.isSuccess

    fun startAudioPreload() = audioPreloader.start()

    fun cancelAudioPreload() = audioPreloader.cancel()

    fun startReplayGainScan() {
        if (replayGainJob != null || replayGainTags.isBusy) return
        val launched = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val catalog = PlayerStorage.active(application).preferences(ReplayGainCatalogName)
                scanReplayGain(application, catalog, library.observeSongs().first()).collect { state ->
                    mutableReplayGainScan.value = state
                    if (state is ReplayGainScanState.Complete) service.value?.refreshMeasuredReplayGain()
                }
            } catch (error: CancellationException) {
                mutableReplayGainScan.value = ReplayGainScanState.Cancelled
                throw error
            } catch (_: Exception) {
                mutableReplayGainScan.value = ReplayGainScanState.Failed
            } finally {
                replayGainJob = null
            }
        }
        replayGainJob = launched.takeUnless { it.isCompleted }
    }

    fun cancelReplayGainScan() {
        replayGainJob?.cancel()
    }

    fun prepareReplayGainTags() {
        if (canPrepareReplayGain()) replayGainTags.prepare()
    }

    fun openTrackAnalysis(song: Song) {
        mutableAnalyzedTrack.value = song
    }

    fun closeTrackAnalysis() {
        mutableAnalyzedTrack.value = null
    }

    fun saveTrackReplayGain(song: Song, adjustment: ReplayGainAdjustment) {
        if (canPrepareReplayGain()) replayGainTags.saveTrack(song, adjustment)
    }

    fun prepareTrackReplayGainTags(song: Song, adjustment: ReplayGainAdjustment) {
        if (canPrepareReplayGain()) replayGainTags.prepareTrack(song, adjustment)
    }

    private fun canPrepareReplayGain(): Boolean =
        replayGainJob == null && (mutableTagEditor.value as? TagEditorUiState.Ready)?.saving != true

    fun importFiles(uris: List<Uri>) = import {
        val accessible = uris.filter(::keepAccess)
        val result = importer.files(accessible)
        result.copy(failed = result.failed + uris.size - accessible.size)
    }

    fun importFolder(uri: Uri) = import {
        importer.keepReadAccess(uri)
        val result = importer.folder(uri)
        val folders = settings.getStringSet("folders", emptySet()).orEmpty() + uri.toString()
        settings.edit().putStringSet("folders", folders).apply()
        result
    }

    fun scanDevice() = import {
        val result = importer.device()
        settings.edit().putBoolean("scan_device", true).apply()
        result
    }

    fun refreshLibrary() = import {
        val folders = settings.getStringSet("folders", emptySet()).orEmpty()
        var result = if (settings.getBoolean("scan_device", false)) importer.device()
        else ImportResult()
        for (folder in folders) {
            val indexed = importer.folder(folder.toUri())
            result = result.copy(imported = result.imported + indexed.imported, failed = result.failed + indexed.failed)
        }
        result
    }

    fun importPlaylist(uri: Uri) = import(isPlaylistImport = true) { playlistFiles.importPlaylist(uri) }

    fun exportPlaylist(playlist: Playlist, uri: Uri) = edit {
        val count = playlistFiles.exportPlaylist(playlist, uri)
        events.send(LibraryEvent.PlaylistExported(count))
    }

    fun exportBackup(uri: Uri) = backupOperation {
        service.value?.checkpointForBackup()
        backup.export(uri)
        events.send(LibraryEvent.BackupExported)
    }

    fun inspectBackup(uri: Uri) = backupOperation {
        val preview = backup.prepareRestore(uri)
        mutableBackup.value = mutableBackup.value.copy(preview = preview)
    }

    fun discardBackupPreview() {
        if (mutableBackup.value.working) return
        val preview = mutableBackup.value.preview ?: return
        mutableBackup.value = mutableBackup.value.copy(preview = null)
        viewModelScope.launch(Dispatchers.IO) { backup.discard(preview.storage) }
    }

    fun restoreBackup() {
        val preview = mutableBackup.value.preview ?: return
        backupOperation(allowPreview = true) {
            activateLibrary(preview.storage)
            mutableBackup.value = mutableBackup.value.copy(preview = null)
        }
    }

    fun returnToPreviousLibrary() = backupOperation {
        val previous = checkNotNull(PlayerStorage.previous(application))
        activateLibrary(previous)
    }

    private suspend fun activateLibrary(storage: PlayerStorage) {
        replayGainTags.stopForLibrarySwitch()
        service.value?.pause()
        service.value?.checkpointForBackup()
        withContext(Dispatchers.IO + NonCancellable) { PlayerStorage.select(application, storage.profile) }
        restartLibrary.send(Unit)
    }

    private fun backupOperation(allowPreview: Boolean = false, work: suspend () -> Unit) {
        val current = mutableBackup.value
        if (current.working || (!allowPreview && current.preview != null)) return
        mutableBackup.value = current.copy(working = true)
        viewModelScope.launch {
            try {
                work()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                events.send(LibraryEvent.BackupFailed)
            } finally {
                mutableBackup.value = mutableBackup.value.copy(working = false)
            }
        }
    }

    fun choosePlaylistSyncFolder(uri: Uri) {
        val current = mutablePlaylistSync.value
        if (current.running) {
            return
        }
        mutablePlaylistSync.value = current.copy(running = true)
        viewModelScope.launch {
            try {
                val name = withContext(Dispatchers.IO) {
                    val resolver = application.contentResolver
                    resolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    val id = DocumentsContract.getTreeDocumentId(uri)
                    val root = DocumentsContract.buildDocumentUriUsingTree(uri, id)
                    resolver.query(root, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        ?: id.substringAfterLast('/').substringAfterLast(':')
                }
                val automatic = current.folder == uri && current.automatic
                settings.edit().putString("playlist_sync_tree", uri.toString())
                    .putString("playlist_sync_folder_name", name)
                    .putBoolean("playlist_sync_automatic", automatic).apply()
                mutablePlaylistSync.value = PlaylistSyncUiState(uri, name, automatic)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                events.send(LibraryEvent.PlaylistSyncFolderFailed)
            } finally {
                mutablePlaylistSync.value = mutablePlaylistSync.value.copy(running = false)
            }
        }
    }

    fun removePlaylistSyncFolder() {
        if (mutablePlaylistSync.value.running) {
            return
        }
        settings.edit().remove("playlist_sync_tree").remove("playlist_sync_folder_name")
            .remove("playlist_sync_automatic").apply()
        mutablePlaylistSync.value = PlaylistSyncUiState(null, null, automatic = false)
    }

    fun setAutomaticPlaylistSync(enabled: Boolean) {
        val current = mutablePlaylistSync.value
        if (current.folder != null) {
            settings.edit().putBoolean("playlist_sync_automatic", enabled).apply()
            mutablePlaylistSync.value = current.copy(automatic = enabled)
        }
    }

    fun syncPlaylists(automatic: Boolean = false) {
        val current = mutablePlaylistSync.value
        val folder = current.folder ?: return
        if (current.running || (automatic && !current.automatic)) {
            return
        }
        mutablePlaylistSync.value = current.copy(running = true)
        viewModelScope.launch {
            try {
                val report = playlistFolderSync.sync(
                    tree = folder,
                    conflictSuffix = { name -> application.getString(R.string.playlist_sync_folder_copy, name) },
                    defaultName = application.getString(R.string.playlists),
                )
                mutablePlaylistSync.value = mutablePlaylistSync.value.copy(report = report)
                if (!automatic || report.imported + report.exported + report.conflicts > 0 || report.issues.isNotEmpty()) {
                    events.send(LibraryEvent.PlaylistsSynced(report))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                events.send(LibraryEvent.PlaylistSyncFolderFailed)
            } finally {
                mutablePlaylistSync.value = mutablePlaylistSync.value.copy(running = false)
            }
        }
    }

    private fun import(isPlaylistImport: Boolean = false, action: suspend () -> ImportResult) {
        if (mutableImporting.value) return
        mutableImporting.value = true
        viewModelScope.launch {
            try {
                val result = action()
                if (!isPlaylistImport && result.imported > 0 && preferences.value.audioPreloadAfterScan) {
                    audioPreloader.start()
                }
                val event = if (isPlaylistImport) LibraryEvent.PlaylistImported(result.imported, result.failed)
                else LibraryEvent.Imported(result.imported, result.failed)
                events.send(event)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                events.send(LibraryEvent.Failed)
            } finally {
                mutableImporting.value = false
            }
        }
    }

    fun toggleFavorite(id: UUID) = edit { library.toggleFavorite(id) }

    fun setSongRating(id: UUID, rating: Int) = edit { library.setRating(id, rating) }

    fun savePlaylist(name: String, existing: Playlist?, initialSong: UUID?) = edit {
        if (existing != null) {
            library.savePlaylist(existing.copy(name = name.trim()))
        } else {
            library.createPlaylist(Playlist(UUID.randomUUID(), name.trim()), listOfNotNull(initialSong))
        }
    }

    fun observeSmartPlaylist(rules: SmartPlaylistRules) = library.observeSmartPlaylist(rules)

    fun saveSmartPlaylist(name: String, rules: SmartPlaylistRules, existingId: UUID?, onComplete: (UUID?) -> Unit) =
        edit(onFailure = { onComplete(null) }) {
            onComplete(library.saveSmartPlaylist(existingId, name, rules))
        }

    fun deletePlaylist(playlist: Playlist) = edit { library.deletePlaylist(playlist.id) }

    fun addToPlaylist(playlist: Playlist, id: UUID) = edit { library.addToPlaylist(playlist.id, listOf(id)) }

    fun removeFromPlaylist(playlist: Playlist, id: UUID) = edit { library.removeFromPlaylist(playlist.id, id) }

    fun movePlaylistEntry(playlist: Playlist, id: UUID, offset: Int) = edit {
        library.movePlaylistEntry(playlist.id, id, offset)
    }

    fun observeGenre(id: UUID) = library.observeGenreTracks(id)

    suspend fun songDetails(id: UUID) = library.getTrack(id)

    fun editTags(song: Song) {
        if (replayGainTags.isBusy) return
        val loading = TagEditorUiState.Loading(song)
        mutableTagEditor.value = loading
        viewModelScope.launch {
            try {
                val track = checkNotNull(library.getTrack(song.id))
                val file = checkNotNull(library.getAudioFile(track.audioFileId))
                val fields = tagWriter.readFields(song.uri.toUri())
                if (mutableTagEditor.value === loading) {
                    mutableTagEditor.value = TagEditorUiState.Ready(song, file.containerFormat, fields)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (mutableTagEditor.value === loading) {
                    mutableTagEditor.value = null
                    events.send(LibraryEvent.TagReadFailed)
                }
            }
        }
    }

    fun changeTag(field: EditableTag, value: String) {
        val current = mutableTagEditor.value as? TagEditorUiState.Ready ?: return
        if (!current.saving) mutableTagEditor.value = current.copy(fields = current.fields + (field to value))
    }

    fun changeTagCover(cover: CoverEdit) {
        val current = mutableTagEditor.value as? TagEditorUiState.Ready ?: return
        if (!current.saving) mutableTagEditor.value = current.copy(cover = cover)
    }

    fun closeTagEditor() {
        if ((mutableTagEditor.value as? TagEditorUiState.Ready)?.saving != true) {
            mutableTagEditor.value = null
        }
    }

    fun saveTags() {
        if (replayGainTags.isBusy) return
        val current = mutableTagEditor.value as? TagEditorUiState.Ready ?: return
        if (current.saving || !current.hasChanges) return
        val saving = current.copy(saving = true, error = null)
        mutableTagEditor.value = saving
        writeTags(saving, current.song.uri.toUri(), canRequestAccess = true)
    }

    fun onTagMediaAccessResult(granted: Boolean) {
        val current = mutableTagEditor.value as? TagEditorUiState.Ready ?: return
        if (!current.saving) return
        if (granted) writeTags(current, current.song.uri.toUri(), canRequestAccess = false) else tagAccessFailed()
    }

    fun onTagDocumentAccessResult(selected: Uri?) {
        val current = mutableTagEditor.value as? TagEditorUiState.Ready ?: return
        if (!current.saving) return
        val original = current.song.uri.toUri()
        if (selected == null || !tagWriter.isSameDocument(original, selected)) {
            tagAccessFailed()
        } else {
            writeTags(current, selected, canRequestAccess = false)
        }
    }

    fun tagAccessFailed() {
        val current = mutableTagEditor.value as? TagEditorUiState.Ready ?: return
        mutableTagEditor.value = current.copy(saving = false, error = R.string.tag_write_access_required)
    }

    private fun writeTags(editor: TagEditorUiState.Ready, writableUri: Uri, canRequestAccess: Boolean) {
        viewModelScope.launch {
            var fileSaved = false
            try {
                val original = editor.song.uri
                val operation: suspend () -> Unit = {
                    withContext(NonCancellable) {
                        tagWriter.write(writableUri, editor.extension, editor.changes())
                        fileSaved = true
                        importer.refreshEditedTrack(editor.song.id)
                    }
                }
                val playback = service.value
                if (playback == null) operation() else playback.editAudioFile(original, operation)
                mutableTagEditor.value = null
                events.send(LibraryEvent.TagsSaved)
            } catch (error: CancellationException) {
                throw error
            } catch (error: TagWriteAccessRequired) {
                if (!canRequestAccess) {
                    tagAccessFailed()
                    return@launch
                }
                val original = editor.song.uri.toUri()
                val request = if (original.authority == MediaStore.AUTHORITY) {
                    runCatching {
                        val permission = MediaStore.createWriteRequest(application.contentResolver, listOf(original))
                        TagAccessRequest.Media(permission.intentSender)
                    }.getOrNull()
                } else {
                    TagAccessRequest.Document(original)
                }
                if (request == null) tagAccessFailed() else tagAccess.send(request)
            } catch (_: OriginalAudioBackupRetained) {
                mutableTagEditor.value = editor.copy(saving = false, error = R.string.tag_backup_retained)
            } catch (_: Exception) {
                mutableTagEditor.value = if (fileSaved) null else editor.copy(saving = false, error = R.string.tag_save_failed)
                if (fileSaved) events.send(LibraryEvent.TagRefreshFailed)
            }
        }
    }

    fun setCrossfeed(crossfeed: CrossfeedSettings) {
        val current = preferences.value
        if (crossfeed == current.playback.crossfeed) return
        mutablePreferences.value = current.copy(playback = current.playback.copy(crossfeed = crossfeed))
        settings.edit().putCrossfeedSettings(crossfeed).apply()
        service.value?.setCrossfeed(crossfeed)
    }

    fun setPreferences(value: LibraryPreferences) {
        val previous = mutablePreferences.value
        mutablePreferences.value = value
        settings.edit()
            .putString("theme", value.theme.name)
            .putString("player_background", value.playerBackground.name)
            .putInt("player_background_speed", value.playerBackgroundSpeed)
            .putBoolean(WaveformProgressKey, value.waveformProgress)
            .putString(WaveformHeightKey, value.waveformHeight.name)
            .putString(SpectrumStyleKey, value.spectrumStyle.name)
            .putString(SpectrumColorKey, value.spectrumColor.name)
            .putBoolean(AudioPreloadKey, value.audioPreloadAfterScan)
            .putString("sort", value.sort.name)
            .putBoolean("descending", value.descending)
            .putInt("lyric_size", value.lyricSize)
            .putBoolean("keep_lyrics_awake", value.keepLyricsAwake)
            .putBoolean("lyrics_overlay", value.floatingLyrics)
            .putPlaybackPreferences(value.playback)
            .putLyricsDisplayPreferences(value.lyricsDisplay)
            .apply()
        if (previous.floatingLyrics != value.floatingLyrics || previous.lyricsDisplay != value.lyricsDisplay) {
            service.value?.refreshLyricsOverlay()
        }
        if (previous.playback != value.playback) service.value?.setPlaybackPreferences(value.playback)
    }

    fun setPlaybackRate(rate: PlaybackRate) {
        val current = mutablePreferences.value
        setPreferences(current.copy(playback = current.playback.copy(rate = rate)))
    }

    private fun edit(onFailure: () -> Unit = {}, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onFailure()
                events.send(LibraryEvent.Failed)
            }
        }
    }

    override fun onCleared() {
        settings.unregisterOnSharedPreferenceChangeListener(playbackRateListener)
        if (bound) application.unbindService(connection)
    }
}

internal sealed interface LibraryEvent {
    data class Imported(val count: Int, val failed: Int) : LibraryEvent
    data class PlaylistImported(val count: Int, val missing: Int) : LibraryEvent
    data class PlaylistExported(val count: Int) : LibraryEvent
    data class PlaylistsSynced(val report: PlaylistSyncReport) : LibraryEvent
    data object PlaylistSyncFolderFailed : LibraryEvent
    data object BackupExported : LibraryEvent
    data object BackupFailed : LibraryEvent
    data object Failed : LibraryEvent
    data object TagReadFailed : LibraryEvent
    data object TagRefreshFailed : LibraryEvent
    data object TagsSaved : LibraryEvent
}
