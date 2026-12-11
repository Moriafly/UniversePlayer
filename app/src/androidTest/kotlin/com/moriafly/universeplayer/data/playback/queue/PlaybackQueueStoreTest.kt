package com.moriafly.universeplayer.data.playback.queue

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.library.Song
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueStoreTest {
    @Test
    fun restoresTheExistingCheckpointAndFallsBackToOlderInlineProgress() {
        val song = UUID.randomUUID()
        val name = "queue-test-${UUID.randomUUID()}"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            preferences.edit()
                .putString("queue", """{"entries":[{"song":"$song","key":7}],"selected":7,"shuffled":true,"repeat":"ALL","position":850,"playing":false}""")
                .putLong("progress_entry", 7)
                .putLong("progress_position", 7_000)
                .putBoolean("progress_playing", true)
                .commit()
            val store = PlaybackQueueStore(preferences)
            val active = store.readActive()
            assertEquals(listOf(StoredQueueTrack(7, song)), active.entries)
            assertEquals(listOf(7L), active.originalOrder)
            assertEquals(7_000L, active.positionMillis)
            assertTrue(active.wasPlaying)
            assertEquals(RepeatMode.ALL, active.repeat)
            assertTrue(active.loopAll)
            assertNull(store.readCatalog().activeId)

            preferences.edit().putLong("progress_entry", 4).commit()
            assertEquals(850L, store.readActive().positionMillis)
            assertFalse(store.readActive().wasPlaying)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test
    fun switchingAndDeletingQueuesKeepsOtherCheckpointsAndDuplicateTracksIndependent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferenceName = "queue-test-${UUID.randomUUID()}"
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val session = StoredPlaybackQueue(
            entries = listOf(StoredQueueTrack(2, first), StoredQueueTrack(1, first)),
            originalOrder = listOf(1, 2),
            selectedKey = 2,
            repeat = RepeatMode.ONE,
            shuffled = true,
            positionMillis = 22_145,
            loopAll = true,
        )
        val named = NamedPlaybackQueue(UUID.randomUUID(), "Drive")
        val drive = StoredPlaybackQueue(
            entries = listOf(StoredQueueTrack(3, second, fromAutoplay = true)),
            originalOrder = listOf(3),
            selectedKey = 3,
        )
        val preferences = context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
        try {
            val store = PlaybackQueueStore(preferences)
            store.saveActive(session, includeEntries = true)
            store.switchActive(null, session, PlaybackQueueCatalog(named.id, listOf(named)), drive)
            store.saveActive(drive.copy(positionMillis = 67_520, wasPlaying = true), includeEntries = false)
            store.saveInactive(null, store.readInactive(null).withAppendedSong(song(second)))

            val reopened = PlaybackQueueStore(context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE))
            assertEquals(PlaybackQueueCatalog(named.id, listOf(named)), reopened.readCatalog())
            assertEquals(drive.copy(positionMillis = 67_520, wasPlaying = true), reopened.readActive())
            val modifiedSession = reopened.readInactive(null)
            assertEquals(listOf(first, first, second), modifiedSession.entries.map(StoredQueueTrack::songId))
            assertEquals(listOf(1L, 2L, 3L), modifiedSession.originalOrder)
            assertEquals(22_145L, modifiedSession.positionMillis)
            assertEquals(RepeatMode.ONE, modifiedSession.repeat)
            assertTrue(modifiedSession.loopAll)
            assertTrue(modifiedSession.resolve(mapOf(first to song(first), second to song(second))).queue.loopAll)
            assertEquals(drive.entries, reopened.readActive().entries)
            assertTrue(reopened.readActive().resolve(mapOf(second to song(second))).queue.current?.fromAutoplay == true)

            reopened.switchActive(
                named.id, reopened.readActive(), PlaybackQueueCatalog(), modifiedSession, deletedId = named.id,
            )
            assertEquals(modifiedSession, reopened.readActive())
            assertEquals(PlaybackQueueCatalog(), reopened.readCatalog())
            assertTrue(reopened.readInactive(named.id).entries.isEmpty())
        } finally {
            context.deleteSharedPreferences(preferenceName)
        }
    }

    @Test
    fun resolvingTracksUsesRedirectsAndKeepsPositionsAttachedToTheirExactQueueEntry() {
        val available = song(UUID.randomUUID())
        val previousId = UUID.randomUUID()
        val missing = UUID.randomUUID()
        val saved = StoredPlaybackQueue(
            entries = listOf(StoredQueueTrack(10, missing), StoredQueueTrack(11, previousId), StoredQueueTrack(12, available.id)),
            originalOrder = listOf(12, 10, 11),
            selectedKey = 11,
            positionMillis = 85_000,
            wasPlaying = true,
        )
        val songs = mapOf(available.id to available, previousId to available)
        val restored = saved.resolve(songs)
        assertEquals(1, restored.missingCount)
        assertEquals(listOf(11L, 12L), restored.queue.entries.map(QueueEntry::key))
        assertEquals(listOf(12L, 11L), restored.originalOrder)
        assertEquals(11L, restored.queue.current?.key)
        assertEquals(59_999L, restored.positionMillis)
        assertTrue(restored.wasPlaying)

        val fallback = saved.copy(selectedKey = 10).resolve(songs)
        assertEquals(11L, fallback.queue.current?.key)
        assertEquals(0L, fallback.positionMillis)
        assertFalse(fallback.wasPlaying)
    }

    private fun song(id: UUID) = Song(
        id = id,
        title = "Local track",
        uri = "content://local/track",
        folder = "",
        artist = "",
        album = "",
        albumId = null,
        trackNumber = 0,
        discNumber = 0,
        durationMillis = 60_000,
        startPositionMillis = 0,
        addedAtEpochMillis = 1,
        isFavorite = false,
        lastPlayedAtEpochMillis = 0,
        playCount = 0,
        artworkRevision = 0,
    )
}
