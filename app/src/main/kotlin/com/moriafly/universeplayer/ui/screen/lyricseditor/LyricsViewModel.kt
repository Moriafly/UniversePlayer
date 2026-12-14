package com.moriafly.universeplayer.ui.screen.lyricseditor

import android.app.Application
import android.net.Uri
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.lyrics.SubtitleOcrModelRequired
import com.moriafly.universeplayer.data.lyrics.AudioLyricsDraftExists
import com.moriafly.universeplayer.data.lyrics.AudioLyricsModelRequired
import com.moriafly.universeplayer.data.lyrics.AudioLyricsModelRejected
import com.moriafly.universeplayer.data.lyrics.ImportedLyrics
import com.moriafly.universeplayer.data.lyrics.LyricsEditorFiles
import com.moriafly.universeplayer.data.lyrics.LyricsExportRequest
import com.moriafly.universeplayer.data.lyrics.lyricSourceFits
import com.moriafly.universeplayer.data.lyrics.playbackLyricDelay
import com.moriafly.universeplayer.data.lyrics.readImportedLyrics
import com.moriafly.universeplayer.data.lyrics.playbackLyrics
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.canSaveLyrics
import com.moriafly.universeplayer.lyrics.formatLrcTime
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import com.moriafly.universeplayer.player.PlaybackService
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class LyricsViewModel(
    private val application: Application,
    private val service: StateFlow<PlaybackService?>,
) : ViewModel() {
    private val library = MusicLibraryRepository(PlayerDatabase.getInstance(application))
    private val settings = PlayerStorage.active(application).preferences("library_preferences")
    private val events = Channel<LyricsMessage>(Channel.BUFFERED)
    val messages = events.receiveAsFlow()

    private val mutableLyricsRevision = MutableStateFlow<Map<UUID, Long>>(emptyMap())
    val lyricsRevision = mutableLyricsRevision.asStateFlow()
    private val editorFiles = LyricsEditorFiles(application)
    private val mutableLyricsEditor = MutableStateFlow<LyricsEditorState?>(null)
    val lyricsEditor = mutableLyricsEditor.asStateFlow()
    private val exportLyrics = Channel<LyricsExportRequest>(Channel.BUFFERED)
    val lyricsExportRequests = exportLyrics.receiveAsFlow()
    private var draftWrite: Job? = null
    private var flushedDraft: Job? = null
    private var draftImportRevision = 0L

    suspend fun loadLyrics(id: UUID): String {
        return playbackLyrics(settings, library, id)
    }

    suspend fun loadLyricDelay(id: UUID): Long = playbackLyricDelay(settings, library, id)

    fun setLyricDelay(id: UUID, delayMillis: Long) {
        settings.edit().putLong("lyric_delay.$id", delayMillis).apply()
        service.value?.refreshLyricsOverlay()
    }

    fun attachLyrics(id: UUID, uris: List<Uri>) = edit {
        val trackId = library.resolveTrackId(id)
        val imported = requireNotNull(withContext(Dispatchers.IO) {
            readImportedLyrics(application, uris) { requireNoExistingDraft(trackId) }
        })
        if (imported.audioTranscription) {
            requireNoExistingDraft(trackId)
            storeImportedDraft(trackId, imported)
        } else {
            settings.edit().putString("lyrics.$trackId", imported.source).apply()
            lyricsChanged(trackId)
        }
    }

    private suspend fun requireNoExistingDraft(trackId: UUID) {
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready
        val unsavedEditor = editor?.song?.id == trackId && editor.source != editor.savedSource
        if (unsavedEditor || editorFiles.readDraft(trackId) != null) throw AudioLyricsDraftExists()
    }

    fun openLyricsEditor(song: Song) {
        if (mutableLyricsEditor.value != null) return
        val opening = LyricsEditorState.Loading(song)
        mutableLyricsEditor.value = opening
        edit(onFailure = { if (mutableLyricsEditor.value === opening) mutableLyricsEditor.value = null }) {
            flushedDraft?.join()
            val id = library.resolveTrackId(song.id)
            val previous = library.getPreviousTrackIds(id)
            val stored = playbackLyrics(settings, library, id)
            val draft = editorFiles.readDraft(id) ?: previous.firstNotNullOfOrNull { old ->
                editorFiles.readDraft(old)?.also {
                    editorFiles.writeDraft(id, it)
                    editorFiles.writeDraft(old, null)
                }
            }
            val delay = playbackLyricDelay(settings, library, id)
            if (mutableLyricsEditor.value === opening) {
                mutableLyricsEditor.value = LyricsEditorState.Ready(
                    song = song.copy(id = id),
                    savedSource = stored,
                    source = draft ?: stored,
                    delayMillis = delay,
                    hasOverride = (listOf(id) + previous).any { settings.contains("lyrics.$it") },
                    recoveredDraft = draft != null && draft != stored,
                )
            }
        }
    }

    fun updateLyricsEditor(source: String) {
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready ?: return
        if (editor.working || source == editor.source) return
        if (!lyricSourceFits(source)) {
            mutableLyricsEditor.value = editor.copy(error = R.string.lyrics_too_long)
            return
        }
        val changed = editor.copy(source = source, error = null)
        mutableLyricsEditor.value = changed
        draftWrite?.cancel()
        draftWrite = viewModelScope.launch {
            delay(280)
            writeLyricsDraft(changed)
        }
    }

    fun checkpointLyricsEditor() {
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready ?: return
        if (editor.working) return
        draftWrite?.cancel()
        val previous = flushedDraft
        flushedDraft = viewModelScope.launch {
            previous?.join()
            writeLyricsDraft(editor)
        }
    }

    fun closeLyricsEditor() {
        if ((mutableLyricsEditor.value as? LyricsEditorState.Ready)?.working == true) return
        checkpointLyricsEditor()
        mutableLyricsEditor.value = null
    }

    private suspend fun writeLyricsDraft(editor: LyricsEditorState.Ready) {
        try {
            editorFiles.writeDraft(editor.song.id, editor.source.takeIf { editor.dirty })
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (mutableLyricsEditor.value === editor) {
                mutableLyricsEditor.value = editor.copy(error = R.string.lyrics_draft_write_failed)
            }
        }
    }

    fun importLyricsDraft(id: UUID, uris: List<Uri>) = edit {
        importIntoOpenEditor(id) {
            withContext(Dispatchers.IO) { readImportedLyrics(application, uris) }
        }
    }

    @MainThread
    internal suspend fun importIntoOpenEditor(id: UUID, read: suspend () -> ImportedLyrics?) {
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready ?: return
        if (editor.working || editor.song.id != id) return
        val request = ++draftImportRevision
        val imported = read()
        val canonicalId = library.resolveTrackId(id)
        // Every edit and reopen creates a new immutable Ready, even for identical text.
        // Recheck after the last suspension, before either editor or disk can be written.
        if (request != draftImportRevision || mutableLyricsEditor.value !== editor || canonicalId != id) return
        storeImportedDraft(canonicalId, requireNotNull(imported))
    }

    private suspend fun storeImportedDraft(canonicalId: UUID, imported: ImportedLyrics) {
        val source = imported.source
        require(source.isNotBlank() && '\u0000' !in source && lyricSourceFits(source))
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready
        if (editor?.song?.id == canonicalId) {
            updateLyricsEditor(source)
            checkpointLyricsEditor()
        } else {
            editorFiles.writeDraft(canonicalId, source)
        }
        if (imported.audioTranscription) {
            events.send(if (imported.limited) LyricsMessage.AUDIO_DRAFT_LIMITED else LyricsMessage.AUDIO_DRAFT)
        }
    }

    fun saveLyricsDraft() = updateSavedLyrics { editor, id, previous ->
        val valid = withContext(Dispatchers.Default) { canSaveLyrics(editor.source) }
        if (!valid) return@updateSavedLyrics editor.copy(working = false, error = R.string.lyrics_invalid_source)
        val edit = settings.edit().putString("lyrics.$id", editor.source)
        previous.forEach { edit.remove("lyrics.$it") }
        check(withContext(Dispatchers.IO) { edit.commit() })
        lyricsChanged(id)
        editor.copy(savedSource = editor.source, hasOverride = true, recoveredDraft = false, working = false)
    }

    fun discardLyricsDraft() = updateSavedLyrics { editor, _, _ ->
        editor.copy(source = editor.savedSource, recoveredDraft = false, working = false)
    }

    fun restoreOriginalLyrics() = updateSavedLyrics { editor, id, previous ->
        val edit = settings.edit().remove("lyrics.$id")
        previous.forEach { edit.remove("lyrics.$it") }
        check(withContext(Dispatchers.IO) { edit.commit() })
        val original = playbackLyrics(settings, library, id)
        lyricsChanged(id)
        editor.copy(source = original, savedSource = original, hasOverride = false, recoveredDraft = false, working = false)
    }

    private fun updateSavedLyrics(
        action: suspend (LyricsEditorState.Ready, UUID, List<UUID>) -> LyricsEditorState.Ready,
    ) {
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready ?: return
        if (editor.working) return
        val working = editor.copy(working = true, error = null)
        mutableLyricsEditor.value = working
        draftWrite?.cancel()
        edit(onFailure = { mutableLyricsEditor.value = editor.copy(error = R.string.operation_failed) }) {
            flushedDraft?.join()
            if (editor.dirty) editorFiles.writeDraft(editor.song.id, editor.source)
            val id = library.resolveTrackId(editor.song.id)
            val previous = library.getPreviousTrackIds(id)
            val result = action(working, id, previous)
            if (result.error == null) {
                editorFiles.writeDraft(id, null)
                (previous + editor.song.id).distinct().filterNot { it == id }.forEach { editorFiles.writeDraft(it, null) }
            }
            mutableLyricsEditor.value = result.copy(song = result.song.copy(id = id))
        }
    }

    fun convertTtmlDraft() = edit {
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready ?: return@edit
        val converted = withContext(Dispatchers.Default) {
            require(lyricsFormat(editor.source) == LyricsFormat.TTML && canSaveLyrics(editor.source))
            buildString {
                for (line in parseLyrics(editor.source)) {
                    val marker = line.timeMillis.takeIf { it >= 0 }?.let { "[${formatLrcTime(it)}]" }.orEmpty()
                    appendLine(marker + line.text.replace('\n', ' '))
                    if (marker.isNotEmpty()) {
                        line.companions.filter { it.kind == LyricCompanionKind.TRANSLATION }.forEach { companion ->
                            appendLine(marker + companion.text.replace('\n', ' '))
                        }
                    }
                }
            }.trimEnd()
        }
        if (mutableLyricsEditor.value === editor) updateLyricsEditor(converted)
    }

    fun requestLyricsExport() = edit {
        val editor = mutableLyricsEditor.value as? LyricsEditorState.Ready ?: return@edit
        require(editor.source.isNotBlank())
        exportLyrics.send(editorFiles.prepareExport(editor.song.title, editor.source))
    }

    fun finishLyricsExport(token: UUID, destination: Uri?) = edit {
        editorFiles.completeExport(token, destination)
        if (destination != null) events.send(LyricsMessage.EXPORTED)
    }

    fun failLyricsExport(token: UUID) = edit {
        editorFiles.completeExport(token, null)
        events.send(LyricsMessage.FAILED)
    }

    private fun lyricsChanged(id: UUID) {
        mutableLyricsRevision.value += id to ((mutableLyricsRevision.value[id] ?: 0L) + 1)
        service.value?.refreshLyricsOverlay()
    }

    private fun edit(onFailure: () -> Unit = {}, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: AudioLyricsDraftExists) {
                onFailure()
                events.send(LyricsMessage.AUDIO_DRAFT_EXISTS)
            } catch (_: AudioLyricsModelRequired) {
                onFailure()
                events.send(LyricsMessage.AUDIO_MODEL_REQUIRED)
            } catch (_: AudioLyricsModelRejected) {
                onFailure()
                events.send(LyricsMessage.AUDIO_MODEL_REJECTED)
            } catch (_: SubtitleOcrModelRequired) {
                onFailure()
                events.send(LyricsMessage.OCR_MODEL_REQUIRED)
            } catch (_: Exception) {
                onFailure()
                events.send(LyricsMessage.FAILED)
            }
        }
    }
}

internal enum class LyricsMessage(@StringRes val text: Int) {
    EXPORTED(R.string.lyrics_exported),
    OCR_MODEL_REQUIRED(R.string.lyrics_ocr_model_required),
    AUDIO_MODEL_REQUIRED(R.string.lyrics_audio_model_required),
    AUDIO_MODEL_REJECTED(R.string.lyrics_audio_model_rejected),
    AUDIO_DRAFT(R.string.lyrics_audio_draft),
    AUDIO_DRAFT_EXISTS(R.string.lyrics_audio_draft_exists),
    AUDIO_DRAFT_LIMITED(R.string.lyrics_audio_draft_limited),
    FAILED(R.string.operation_failed),
}
