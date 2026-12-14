package com.moriafly.universeplayer.ui.screen.lyricseditor

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.lyrics.ImportedLyrics
import com.moriafly.universeplayer.data.lyrics.LyricsEditorFiles
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LyricsDraftImportTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val song = Song(
        id = UUID.randomUUID(), title = "Test", uri = "", folder = "", artist = "", album = "", albumId = null,
        trackNumber = 0, discNumber = 0, durationMillis = 0, startPositionMillis = 0, addedAtEpochMillis = 0,
        isFavorite = false, lastPlayedAtEpochMillis = 0, playCount = 0, artworkRevision = 0,
    )

    @Test fun unchangedEditorAcceptsTranscription() = checkImport("recognized", accept = true) {}

    @Test fun typingDuringImportWins() = checkImport("mine") {
        updateLyricsEditor("mine")
    }

    @Test fun undoDoesNotRevivePendingImport() = checkImport("") {
        updateLyricsEditor("mine")
        updateLyricsEditor("")
    }

    @Test fun closedEditorKeepsItsCheckpoint() = checkImport("mine") {
        updateLyricsEditor("mine")
        closeLyricsEditor()
    }

    @Test fun reopeningSameSongDoesNotRevivePendingImport() = checkImport("") {
        closeLyricsEditor()
        open(song)
    }

    @Test fun switchingSongsDoesNotWriteToEitherDraft() = checkImport("") {
        closeLyricsEditor()
        open(song.copy(id = UUID.randomUUID()))
    }

    @Test fun newerImportSupersedesEarlierEvenWhenSourceIsUnchanged() = checkImport("existing", "existing") {
        importIntoOpenEditor(song.id) { ImportedLyrics("existing") }
    }

    private suspend fun LyricsViewModel.open(target: Song): LyricsEditorState.Ready {
        openLyricsEditor(target)
        return lyricsEditor.filterIsInstance<LyricsEditorState.Ready>().first()
    }

    private fun checkImport(
        expected: String,
        initial: String = "",
        accept: Boolean = false,
        whileReading: suspend LyricsViewModel.() -> Unit,
    ) = runBlocking<Unit> {
        withTimeout(10_000) {
            withContext(Dispatchers.Main) {
                val model = LyricsViewModel(app, MutableStateFlow(null))
                model.open(song)
                if (initial.isNotEmpty()) model.updateLyricsEditor(initial)
                try {
                    coroutineScope {
                        val result = CompletableDeferred<ImportedLyrics>()
                        val pending = async(start = CoroutineStart.UNDISPATCHED) {
                            model.importIntoOpenEditor(song.id) { result.await() }
                        }
                        model.whileReading()
                        // Let close finish persisting before releasing a late result.
                        model.viewModelScope.coroutineContext.job.children.toList().joinAll()
                        val before = model.lyricsEditor.value
                        result.complete(ImportedLyrics("recognized", audioTranscription = true))
                        pending.await()
                        if (!accept) assertSame(before, model.lyricsEditor.value)
                    }
                    val editor = model.lyricsEditor.value as? LyricsEditorState.Ready
                    if (editor != null) {
                        assertEquals(if (editor.song.id == song.id) expected else "", editor.source)
                        model.closeLyricsEditor()
                    }
                    // Reopening waits for the close checkpoint before reading the on-disk draft.
                    assertEquals(expected, model.open(song).source)
                } finally {
                    LyricsEditorFiles(app).writeDraft(song.id, null)
                }
            }
        }
    }
}
