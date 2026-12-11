package com.moriafly.universeplayer.data.playback.queue

import com.moriafly.universeplayer.data.library.Song
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalAutoplayTest {
    @Test
    fun ranksUnheardTracksByArtistAndGenreBeforeFavorites() {
        val current = song(1, "North")
        val recent = song(2, "North")
        val artist = song(3, "north")
        val genre = song(4)
        val favorite = song(5).copy(isFavorite = true)
        val genres = mapOf(current.id to setOf("ambient"), genre.id to setOf("ambient"))
        val history = listOf(QueueEntry(2, recent), QueueEntry(1, current))
        val library = listOf(current, recent, favorite, genre, artist)

        assertEquals(artist, suggestAutoplaySong(current, history, library, genres, emptySet(), null))
        assertEquals(genre, suggestAutoplaySong(current, history, library, genres, setOf(artist.id), null))
    }

    @Test
    fun skipsCurrentMissingFailedAndEditedFiles() {
        val current = song(1)
        val missing = song(2).copy(uri = "universe-library:missing")
        val failed = song(3)
        val edited = song(4)
        val library = listOf(current, missing, failed, edited)

        assertNull(suggestAutoplaySong(current, emptyList(), library, emptyMap(), setOf(failed.id), edited.uri))
    }

    @Test
    fun rotatesSmallLibrariesWithoutImmediatelyRepeatingTheCurrentTrack() {
        val oldest = song(1)
        val last = song(2)
        val current = song(3)
        val history = listOf(QueueEntry(1, oldest), QueueEntry(2, last), QueueEntry(3, current))
        val library = listOf(current, last, oldest)

        assertEquals(oldest, suggestAutoplaySong(current, history, library, emptyMap(), emptySet(), null))
    }

    private fun song(key: Long, artist: String = "") = Song(
        id = UUID(0, key),
        title = "Song $key",
        uri = "content://local/$key",
        folder = "",
        artist = artist,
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
