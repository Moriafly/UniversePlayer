package com.moriafly.universeplayer.data.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.ListeningSession
import com.moriafly.universeplayer.data.entity.ListeningSpan
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.playback.PlaybackState
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListeningHistoryTest {
    @Test
    fun countsOutputTimeAndRejectsASeekAsACompletion() {
        val snapshots = mutableMapOf<UUID, ListeningSpan>()
        val sessions = mutableMapOf<UUID, ListeningSession>()
        var wall = 10_000L
        val recorder = ListeningRecorder({ wall }) { current, span ->
            sessions[current.id] = current
            if (span != null) snapshots[span.id] = span
        }
        val song = Song(
            UUID.randomUUID(), "A", "file:///a.wav", "", "Artist", "", null, 0, 0,
            8_000L, 0L, 0L, false, 0L, 0L, 0L,
        )
        val state = PlaybackState(PlaybackPhase.PLAYING, DsdOutput.D2P, durationMillis = song.durationMillis)
        recorder.start(song, 0L, state)
        wall += 1_000
        val first = state.copy(positionMillis = 1_000, renderedAudioMillis = 1_000)
        recorder.observe(first)
        recorder.interrupt(first)

        wall += 20_000
        val paused = first.copy(phase = PlaybackPhase.PAUSED, positionMillis = 4_000)
        recorder.interrupt(paused, seekForwardMillis = 3_000)
        wall += 2_000
        recorder.finish(
            paused.copy(phase = PlaybackPhase.ENDED, positionMillis = 8_000, renderedAudioMillis = 3_000, playbackSpeed = 2f),
            natural = true,
        )
        val firstSession = sessions.values.single()
        assertEquals(3_000L, snapshots.values.sumOf { it.endedAt - it.startedAt })
        assertEquals(2, snapshots.size)
        assertEquals(wall, firstSession.qualifiedAt)
        assertNull(firstSession.completedAt)

        val next = state.copy(renderedAudioMillis = 3_000L)
        recorder.start(song, 0L, next)
        wall += 8_000
        recorder.finish(
            next.copy(phase = PlaybackPhase.ENDED, positionMillis = 8_000L, renderedAudioMillis = 11_000L),
            natural = true,
        )
        assertNotNull(sessions.values.single { it.id != firstSession.id }.completedAt)
        assertEquals(11_000L, snapshots.values.sumOf { it.endedAt - it.startedAt })
    }

    @Test
    fun extendsTheSameSpanAndClipsItAtLocalMidnight() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PlayerDatabase::class.java).build()
        try {
            val day = LocalDate.of(2026, 11, 1)
            val zone = ZoneId.of("America/New_York")
            val before = ListeningRange(day, day, zone)
            val after = ListeningRange(day.plusDays(1), day.plusDays(1), zone)
            val midnight = before.until
            assertEquals(25 * 60 * 60 * 1_000L, midnight - before.from)
            val session = ListeningSession(UUID.randomUUID(), UUID.randomUUID(), "A", "Artist", "Album", null)
            val span = ListeningSpan(UUID.randomUUID(), session.id, midnight - 2_000, midnight - 1_000)
            val dao = db.listeningHistoryDao()
            dao.save(session, span)
            dao.save(session.copy(qualifiedAt = midnight + 1_000, completedAt = midnight + 2_000), span.copy(endedAt = midnight + 3_000))
            val firstDay = buildListeningReport(before, dao.observe(before.from, before.until).first(), emptyList(), emptyList())
            val secondDay = buildListeningReport(after, dao.observe(after.from, after.until).first(), emptyList(), emptyList())

            assertEquals(2_000L, firstDay.listenedMillis)
            assertEquals(0, firstDay.plays)
            assertEquals(3_000L, secondDay.listenedMillis)
            assertEquals(1, secondDay.plays)
            assertEquals(1, secondDay.completions)
            assertEquals(3_000L, secondDay.tracks.single().listenedMillis)
            assertEquals(3_000L, secondDay.artists.single().listenedMillis)
            assertEquals(3_000L, secondDay.albums.single().listenedMillis)
            assertEquals(day.plusDays(1), secondDay.days.single().date)
            assertEquals("A", secondDay.history.single().title)
        } finally {
            db.close()
        }
    }
}
