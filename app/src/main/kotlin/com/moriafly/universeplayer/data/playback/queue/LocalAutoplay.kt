package com.moriafly.universeplayer.data.playback.queue

import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.library.UnavailableAudioPrefix
import java.util.UUID

internal fun suggestAutoplaySong(
    current: Song,
    recent: List<QueueEntry>,
    songs: List<Song>,
    genresBySong: Map<UUID, Set<String>>,
    unavailableSongs: Set<UUID>,
    fileBeingEdited: String?,
): Song? {
    val recentRanks = recent.withIndex().associate { (index, entry) -> entry.song.id to index }
    val genres = genresBySong[current.id].orEmpty()
    return songs.asSequence()
        .filter { candidate ->
            candidate.id != current.id && candidate.id !in unavailableSongs &&
                candidate.uri != fileBeingEdited && !candidate.uri.startsWith(UnavailableAudioPrefix)
        }
        .minWithOrNull(
            compareBy<Song> { recentRanks[it.id] ?: -1 }
                .thenByDescending {
                    val sharedArtist = current.artist.isNotBlank() && current.artist.equals(it.artist, ignoreCase = true)
                    val sharedGenre = genresBySong[it.id].orEmpty().any(genres::contains)
                    val sharedAlbum = current.albumId != null && current.albumId == it.albumId
                    (if (sharedArtist) 4 else 0) + (if (sharedGenre) 2 else 0) + (if (sharedAlbum) 1 else 0)
                }
                .thenByDescending(Song::isFavorite)
                .thenBy(Song::lastPlayedAtEpochMillis)
                .thenBy(Song::playCount)
                .thenBy(Song::id),
        )
}
