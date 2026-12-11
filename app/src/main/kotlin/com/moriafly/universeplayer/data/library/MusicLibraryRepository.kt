package com.moriafly.universeplayer.data.library

import androidx.room.withTransaction
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.AlbumArtist
import com.moriafly.universeplayer.data.entity.AlbumTrack
import com.moriafly.universeplayer.data.entity.AudioFile
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistEntry
import com.moriafly.universeplayer.data.entity.Track
import com.moriafly.universeplayer.data.entity.TrackArtist
import com.moriafly.universeplayer.data.entity.TrackGenre
import com.moriafly.universeplayer.data.entity.TrackTag
import com.moriafly.universeplayer.data.entity.TrackUserState
import com.moriafly.universeplayer.data.metadata.ArtistDetails
import com.moriafly.universeplayer.data.metadata.AudioFileDetails
import com.moriafly.universeplayer.data.metadata.GenreDetails
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

internal class MusicLibraryRepository(
    private val database: PlayerDatabase,
) {
    private val dao = database.musicLibraryDao()

    fun observeSongs() = dao.observeSongs()
    fun observeSongGenres() = dao.observeSongGenres()
    fun observePlaylists() = dao.observePlaylists()
    fun observePlaylistEntries() = dao.observePlaylistEntries()

    suspend fun savePlaylist(playlist: Playlist) = dao.savePlaylist(playlist)
    suspend fun deletePlaylist(id: UUID) = dao.deletePlaylist(id)

    suspend fun addToPlaylist(playlistId: UUID, trackIds: List<UUID>) = database.withTransaction {
        var position = dao.nextPlaylistPosition(playlistId)
        for (id in trackIds) {
            dao.addPlaylistEntry(PlaylistEntry(playlistId, id, position++))
        }
    }

    suspend fun removeFromPlaylist(playlistId: UUID, trackId: UUID) =
        dao.removePlaylistEntry(playlistId, trackId)

    suspend fun movePlaylistEntry(playlistId: UUID, trackId: UUID, offset: Int) = database.withTransaction {
        val entries = dao.getPlaylistEntries(playlistId)
        val index = entries.indexOfFirst { it.trackId == trackId }
        val target = index + offset
        if (index !in entries.indices || target !in entries.indices || index == target) return@withTransaction
        val sourceEntry = entries[index]
        val targetEntry = entries[target]
        dao.updatePlaylistEntries(listOf(
            sourceEntry.copy(position = targetEntry.position),
            targetEntry.copy(position = sourceEntry.position),
        ))
    }

    suspend fun getPlaylistEntries(id: UUID) = dao.getPlaylistEntries(id)

    suspend fun createPlaylist(playlist: Playlist, trackIds: List<UUID>) = database.withTransaction {
        dao.savePlaylist(playlist)
        insertPlaylistTracks(playlist.id, trackIds)
    }

    private suspend fun insertPlaylistTracks(playlistId: UUID, trackIds: List<UUID>) {
        val entries = trackIds.distinct()
        entries.forEachIndexed { index, id ->
            dao.addPlaylistEntry(PlaylistEntry(playlistId, id, index.toLong()))
        }
    }

    suspend fun toggleFavorite(id: UUID) = updateUserState(id) { copy(isFavorite = !isFavorite) }

    suspend fun recordPlay(id: UUID) = updateUserState(id) {
        val now = System.currentTimeMillis().coerceAtLeast(lastPlayedAtEpochMillis)
        copy(
            playCount = playCount + 1,
            firstPlayedAtEpochMillis = firstPlayedAtEpochMillis.takeIf { it != 0L } ?: now,
            lastPlayedAtEpochMillis = now,
        )
    }

    private suspend fun updateUserState(
        id: UUID,
        update: TrackUserState.() -> TrackUserState,
    ) = database.withTransaction {
        if (dao.getTrack(id) == null) return@withTransaction
        val state = dao.getTrackUserState(id) ?: TrackUserState(
            trackId = id,
            isFavorite = false,
            rating = 0,
            playCount = 0,
            skipCount = 0,
            cumulativePlayedMillis = 0,
            firstPlayedAtEpochMillis = 0,
            lastPlayedAtEpochMillis = 0,
            lastSkippedAtEpochMillis = 0,
            resumePositionMillis = 0,
            notes = "",
        )
        dao.upsertTrackUserState(state.update())
    }

    suspend fun getTracks(after: TrackCursor?, limit: Int): List<LibraryTrack> {
        require(limit > 0)
        return if (after == null) {
            dao.getTracks(limit)
        } else {
            dao.getTracksAfter(
                addedAtEpochMillis = after.addedAtEpochMillis,
                trackId = after.trackId,
                limit = limit,
            )
        }
    }

    suspend fun getTrack(trackId: UUID) = dao.getTrack(trackId)

    suspend fun getAudioFile(audioFileId: UUID) = dao.getAudioFile(audioFileId)

    suspend fun getAlbumPlacement(trackId: UUID) = dao.getAlbumPlacement(trackId)

    fun observeAlbums() = dao.observeAlbums()

    fun observeArtists() = dao.observeArtists()

    fun observeGenres() = dao.observeGenres()

    fun observeAlbumTracks(albumId: UUID) = dao.observeAlbumTracks(albumId)

    fun observeAlbumsByAlbumArtist(artistId: UUID) = dao.observeAlbumsByAlbumArtist(artistId)

    fun observeAlbumsByTrackArtist(artistId: UUID) = dao.observeAlbumsByTrackArtist(artistId)

    fun observeArtistTracks(artistId: UUID) = dao.observeArtistTracks(artistId)

    fun observeGenreTracks(genreId: UUID) = dao.observeGenreTracks(genreId)

    fun observeTrackArtists(trackId: UUID) = dao.observeTrackArtists(trackId)

    fun observeAlbumArtists(albumId: UUID) = dao.observeAlbumArtists(albumId)

    fun observeTrackTags(trackId: UUID) = dao.observeTrackTags(trackId)

    fun observeTrackUserState(trackId: UUID) = dao.observeTrackUserState(trackId)

    suspend fun saveTrackUserState(state: TrackUserState) = dao.upsertTrackUserState(state)

    suspend fun indexTrack(metadata: TrackMetadata): UUID = database.withTransaction {
        val audioFileId = indexAudioFile(metadata)
        val existing = dao.findTrackCursor(
            audioFileId = audioFileId,
            sourceStreamIndex = metadata.sourceStreamIndex,
            startPositionMillis = metadata.startPositionMillis,
        )
        val trackId = existing?.trackId ?: UUID.randomUUID()
        dao.upsertTrack(
            metadata.toTrack(
                id = trackId,
                audioFileId = audioFileId,
                addedAtEpochMillis = existing?.addedAtEpochMillis ?: System.currentTimeMillis(),
            )
        )

        val albumPlacement = metadata.albumPlacement
        if (albumPlacement == null) {
            dao.deleteAlbumTrack(trackId)
        } else {
            val albumId = indexAlbum(albumPlacement.album)
            dao.upsertAlbumTrack(
                AlbumTrack(
                    trackId = trackId,
                    albumId = albumId,
                    discNumber = albumPlacement.discNumber,
                    trackNumber = albumPlacement.trackNumber,
                    printedTrackNumber = albumPlacement.printedTrackNumber,
                    discTitle = albumPlacement.discTitle,
                )
            )
        }

        dao.deleteTrackArtists(trackId)
        dao.insertTrackArtists(
            metadata.artists.mapIndexed { position, artist ->
                TrackArtist(
                    trackId = trackId,
                    artistId = indexArtist(artist),
                    position = position,
                    creditedName = artist.creditedName,
                    role = artist.role,
                    instrument = artist.instrument,
                    joinPhrase = artist.joinPhrase,
                )
            }
        )

        dao.deleteTrackGenres(trackId)
        dao.insertTrackGenres(
            metadata.genres.filter { it.name.isNotBlank() }
                .associateBy { genre ->
                    Normalizer.normalize(genre.name.trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)
                }
                .map { (normalizedName, genre) ->
                    val genreId = indexGenre(genre = genre, normalizedName = normalizedName)
                    TrackGenre(trackId = trackId, genreId = genreId)
                }
        )

        dao.deleteTrackTags(trackId)
        dao.insertTrackTags(
            metadata.rawTags.mapIndexed { position, tag ->
                TrackTag(
                    trackId = trackId,
                    position = position,
                    namespace = tag.namespace,
                    name = tag.name,
                    value = tag.value,
                )
            }
        )
        trackId
    }

    suspend fun removeAudioFile(uri: String): Boolean = dao.deleteAudioFile(uri) > 0

    private suspend fun indexAudioFile(metadata: TrackMetadata): UUID {
        val existing = dao.findAudioFile(metadata.audioUri)
        if (existing != null && metadata.fileDetails == AudioFileDetails.Unknown) {
            return existing.id
        }
        val audioFile = metadata.toAudioFile(existing?.id ?: UUID.randomUUID())
        if (audioFile != existing) {
            dao.upsertAudioFile(audioFile)
        }
        return audioFile.id
    }

    private suspend fun indexAlbum(metadata: AlbumMetadata): UUID {
        val albumId = dao.findAlbumId(metadata.identityKey) ?: UUID.randomUUID()
        dao.upsertAlbum(metadata.toAlbum(albumId))
        dao.deleteAlbumArtists(albumId)
        dao.insertAlbumArtists(
            metadata.artists.mapIndexed { position, artist ->
                AlbumArtist(
                    albumId = albumId,
                    artistId = indexArtist(artist),
                    position = position,
                    creditedName = artist.creditedName,
                    role = artist.role,
                    instrument = artist.instrument,
                    joinPhrase = artist.joinPhrase,
                )
            }
        )
        return albumId
    }

    private suspend fun indexArtist(credit: ArtistCredit): UUID {
        val existing = dao.findArtist(credit.identityKey)
        val artist = if (existing != null && credit.details == ArtistDetails.Unknown) {
            existing.copy(name = credit.name)
        } else {
            credit.toArtist(existing?.id ?: UUID.randomUUID())
        }
        if (artist != existing) {
            dao.upsertArtist(artist)
        }
        return artist.id
    }

    private suspend fun indexGenre(genre: GenreMetadata, normalizedName: String): UUID {
        val existing = dao.findGenre(normalizedName)
        if (existing != null && genre.details == GenreDetails.Unknown) {
            return existing.id
        }
        val row = genre.toGenre(
            id = existing?.id ?: UUID.randomUUID(),
            normalizedName = normalizedName,
            displayName = existing?.name ?: genre.name.trim(),
        )
        if (row != existing) {
            dao.upsertGenre(row)
        }
        return row.id
    }
}
