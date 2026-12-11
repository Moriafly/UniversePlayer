package com.moriafly.universeplayer.data.library

import androidx.room.withTransaction
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.AlbumArtist
import com.moriafly.universeplayer.data.entity.AlbumRipLog
import com.moriafly.universeplayer.data.entity.AlbumTrack
import com.moriafly.universeplayer.data.entity.AudioFile
import com.moriafly.universeplayer.data.entity.AudioFileAlias
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistEntry
import com.moriafly.universeplayer.data.entity.PlaylistSyncLink
import com.moriafly.universeplayer.data.entity.Track
import com.moriafly.universeplayer.data.entity.TrackArtist
import com.moriafly.universeplayer.data.entity.TrackGenre
import com.moriafly.universeplayer.data.entity.TrackRedirect
import com.moriafly.universeplayer.data.entity.TrackTag
import com.moriafly.universeplayer.data.entity.TrackUserState
import com.moriafly.universeplayer.data.metadata.ArtistDetails
import com.moriafly.universeplayer.data.metadata.AudioFileDetails
import com.moriafly.universeplayer.data.metadata.GenreDetails
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn

internal class MusicLibraryRepository(
    private val database: PlayerDatabase,
) {
    private val dao = database.musicLibraryDao()

    fun observeSongs() = dao.observeSongs()
    fun observeSongGenres() = dao.observeSongGenres()
    fun observePlaylists() = dao.observePlaylists()
    fun observePlaylistEntries() = dao.observePlaylistEntries()
    fun observeTrackRedirects() = dao.observeTrackRedirects()

    suspend fun getSong(id: UUID): Song? = dao.getSong(resolveTrackId(id))

    fun observeRipLogs(albumId: UUID) = dao.observeRipLogs(albumId)

    suspend fun attachRipLog(log: AlbumRipLog) = database.withTransaction {
        if (!dao.hasIdenticalRipLog(log.albumId, log.text, log.sourceUri)) dao.upsertRipLog(log)
    }

    suspend fun matchRipLogAlbum(log: RipLog, trackIds: Set<UUID>): UUID? = database.withTransaction {
        log.matchAlbum(trackIds.chunked(500).flatMap { dao.getRipLogCandidates(it) })
    }

    suspend fun removeDuplicates(choices: List<DuplicateRemoval>): Int = database.withTransaction {
        if (choices.isEmpty()) return@withTransaction 0
        val groups = findPossibleDuplicates(dao.getSongs()).mapTo(hashSetOf()) { group -> group.mapTo(hashSetOf(), Song::id) }
        if (choices.any { !groups.remove(it.members) }) return@withTransaction 0
        for (choice in choices) {
            for (id in choice.removed) {
                val source = checkNotNull(dao.getTrack(id))
                val retained = checkNotNull(dao.getTrack(choice.preferred))
                mergeTrackState(source, retained)
            }
        }
        choices.sumOf { it.removed.size }
    }

    fun observeSmartPlaylist(rules: SmartPlaylistRules) = combine(
        dao.observeSongs().distinctUntilChanged(),
        if (rules.usesGenres) dao.observeSongGenres().distinctUntilChanged() else flowOf(emptyList()),
        flow {
            do {
                val now = System.currentTimeMillis()
                emit(Unit)
                if (!rules.usesTime) break
                delay(60_000 - Math.floorMod(now, 60_000L))
            } while (true)
        },
    ) { songs, genres, _ ->
        rules.evaluate(songs, genres.groupBy(SongGenre::trackId, SongGenre::name), System.currentTimeMillis())
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    suspend fun saveSmartPlaylist(existingId: UUID?, name: String, rules: SmartPlaylistRules): UUID =
        database.withTransaction {
            require(name.isNotBlank() && rules.isValid)
            val id = existingId ?: UUID.randomUUID()
            if (existingId != null) require(dao.getPlaylist(existingId)?.smartRules != null)
            dao.savePlaylist(Playlist(id, name.trim(), rules))
            id
        }

    suspend fun playlistContentsForExport(id: UUID): PlaylistContents = database.withTransaction {
        val playlist = checkNotNull(dao.getPlaylist(id))
        val rules = playlist.smartRules ?: return@withTransaction PlaylistContents(
            playlist,
            dao.getPlaylistEntries(id).map(PlaylistEntry::trackId),
        )
        val genres = if (rules.usesGenres) dao.getSongGenres() else emptyList()
        val tracks = rules.evaluate(
            dao.getSongs(),
            genres.groupBy(SongGenre::trackId, SongGenre::name),
            System.currentTimeMillis(),
        )
        PlaylistContents(playlist, tracks.map(Song::id))
    }

    suspend fun resolveTrackId(id: UUID): UUID = dao.getTrackRedirect(id) ?: id

    suspend fun getPreviousTrackIds(id: UUID): List<UUID> = dao.getPreviousTrackIds(id)

    suspend fun savePlaylist(playlist: Playlist) = dao.savePlaylist(playlist)
    suspend fun deletePlaylist(id: UUID) = dao.deletePlaylist(id)

    suspend fun addToPlaylist(playlistId: UUID, trackIds: List<UUID>) = database.withTransaction {
        require(checkNotNull(dao.getPlaylist(playlistId)).smartRules == null)
        var position = dao.nextPlaylistPosition(playlistId)
        for (id in trackIds) {
            dao.addPlaylistEntry(PlaylistEntry(playlistId, resolveTrackId(id), position++))
        }
    }

    suspend fun removeFromPlaylist(playlistId: UUID, trackId: UUID) =
        dao.removePlaylistEntry(playlistId, resolveTrackId(trackId))

    suspend fun movePlaylistEntry(playlistId: UUID, trackId: UUID, offset: Int) = database.withTransaction {
        val entries = dao.getPlaylistEntries(playlistId)
        val currentId = resolveTrackId(trackId)
        val index = entries.indexOfFirst { it.trackId == currentId }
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

    suspend fun getPlaylistsWithEntries(): List<PlaylistContents> = database.withTransaction {
        val entries = dao.getAllPlaylistEntries().groupBy(PlaylistEntry::playlistId)
        dao.getManualPlaylists().map { playlist ->
            PlaylistContents(playlist, entries[playlist.id].orEmpty().map(PlaylistEntry::trackId))
        }
    }

    suspend fun getPlaylistSyncLinks(folderUri: String) = dao.getPlaylistSyncLinks(folderUri)

    suspend fun savePlaylistSyncLink(link: PlaylistSyncLink, previous: PlaylistSyncLink?) = database.withTransaction {
        storeSyncLink(link, previous)
    }

    suspend fun applyPlaylistFromSync(
        expected: PlaylistContents?,
        incoming: PlaylistContents,
        link: PlaylistSyncLink,
        previous: PlaylistSyncLink?,
    ): Boolean = database.withTransaction {
        require(incoming.playlist.smartRules == null)
        if (expected != null) {
            val id = expected.playlist.id
            val current = dao.getPlaylist(id) ?: return@withTransaction false
            val tracks = dao.getPlaylistEntries(id).map(PlaylistEntry::trackId)
            if (PlaylistContents(current, tracks) != expected) {
                return@withTransaction false
            }
        }
        val id = incoming.playlist.id
        if (expected?.playlist?.id != id && dao.getPlaylist(id) != null) {
            return@withTransaction false
        }
        dao.savePlaylist(incoming.playlist)
        dao.removeAllPlaylistEntries(id)
        insertPlaylistTracks(id, incoming.trackIds)
        storeSyncLink(link, previous)
        true
    }

    private suspend fun storeSyncLink(link: PlaylistSyncLink, previous: PlaylistSyncLink?) {
        if (previous != null && previous.relativePath != link.relativePath) {
            dao.removePlaylistSyncLink(previous.folderUri, previous.relativePath)
        }
        dao.savePlaylistSyncLink(link)
    }

    suspend fun createPlaylist(playlist: Playlist, trackIds: List<UUID>) = database.withTransaction {
        require(playlist.smartRules == null)
        dao.savePlaylist(playlist)
        insertPlaylistTracks(playlist.id, trackIds)
    }

    private suspend fun insertPlaylistTracks(playlistId: UUID, trackIds: List<UUID>) {
        val entries = trackIds.map { resolveTrackId(it) }.distinct()
        entries.forEachIndexed { index, id ->
            dao.addPlaylistEntry(PlaylistEntry(playlistId, id, index.toLong()))
        }
    }

    suspend fun toggleFavorite(id: UUID) = updateUserState(id) { copy(isFavorite = !isFavorite) }

    suspend fun setRating(id: UUID, rating: Int) = updateUserState(id) { copy(rating = rating) }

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
        val trackId = resolveTrackId(id)
        if (dao.getTrack(trackId) == null) return@withTransaction
        val state = dao.getTrackUserState(trackId) ?: TrackUserState(
            trackId = trackId,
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

    suspend fun getTrack(trackId: UUID) = dao.getTrack(resolveTrackId(trackId))

    suspend fun isCueTrack(id: UUID) = dao.isCueTrack(resolveTrackId(id))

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

    suspend fun getFilesWithoutAliases() = dao.getFilesWithoutAliases()

    suspend fun getFilesForAliases(uris: List<String>) = dao.getFilesForAliases(uris)

    fun observeFilesToReconnect() = dao.observeFilesToReconnect()

    suspend fun hasFilesToReconnect() = dao.hasFilesToReconnect()

    suspend fun getFilesToReconnect(signature: String) = dao.getFilesToReconnect(signature)

    suspend fun reconnectAudioFile(id: UUID, metadata: TrackMetadata, aliases: List<String>): UUID? = database.withTransaction {
        val file = dao.getAudioFile(id)?.takeIf { it.uri.startsWith(UnavailableAudioPrefix) } ?: return@withTransaction null
        val track = dao.getTracksForFile(id).firstOrNull() ?: return@withTransaction null
        if (dao.findAudioFile(metadata.audioUri) != null || dao.getFilesForAliases(aliases).isNotEmpty()) {
            return@withTransaction null
        }
        val connected = metadata.toAudioFile(id).copy(reconnectSignature = file.reconnectSignature)
        dao.upsertAudioFile(connected)
        dao.upsertAudioFileAliases(aliases.map { AudioFileAlias(it, id) })
        track.id
    }

    suspend fun registerExistingFileAliases(fileId: UUID, aliases: List<String>) = database.withTransaction {
        val file = dao.getAudioFile(fileId) ?: return@withTransaction
        val known = dao.getFilesForAliases(aliases)
        val retained = known.firstOrNull() ?: file
        mergeFilesInto(retained, known + file)
        dao.upsertAudioFileAliases(aliases.map { AudioFileAlias(it, retained.id) })
    }

    suspend fun indexTrack(
        metadata: TrackMetadata,
        aliases: List<String> = emptyList(),
        preferredUri: String = metadata.audioUri,
        keepSyncedLyrics: Boolean = false,
    ): UUID = database.withTransaction {
        val audioFileId = indexAudioFile(metadata, aliases, preferredUri)
        if (metadata.sourceStreamIndex == 0 && metadata.startPositionMillis == 0L) {
            val firstCueTrack = dao.getCueTracksForFile(audioFileId).firstOrNull()
            if (firstCueTrack != null) return@withTransaction firstCueTrack.trackId
        }
        val existing = dao.findTrackCursor(
            audioFileId = audioFileId,
            sourceStreamIndex = metadata.sourceStreamIndex,
            startPositionMillis = metadata.startPositionMillis,
        )
        indexTrackMetadata(metadata, audioFileId, existing, keepSyncedLyrics)
    }

    suspend fun indexCueTracks(
        segments: List<CueTrackImport>,
        aliases: List<String>,
        preferredUri: String,
    ): List<UUID> = database.withTransaction {
        val first = segments.first().metadata
        require(segments.map(CueTrackImport::number).distinct().size == segments.size)
        require(segments.all { (_, track) -> track.audioUri == first.audioUri && track.sourceStreamIndex == 0 })
        require(segments.zipWithNext().all { (current, next) ->
            current.metadata.startPositionMillis < next.metadata.startPositionMillis
        })
        val audioFileId = indexAudioFile(first, aliases, preferredUri)
        val tracks = dao.getTracksForFile(audioFileId).filter { it.sourceStreamIndex == 0 }
        val cues = dao.getCueTracksForFile(audioFileId)
        val byNumber = cues.associate { it.number to it.trackId }
        val byPosition = tracks.associateBy(Track::startPositionMillis)
        val byId = tracks.associateBy(Track::id)
        val used = segments.mapNotNullTo(mutableSetOf()) { byNumber[it.number] }
        val matched = segments.mapIndexed { index, (number, track) ->
            byNumber[number]?.let(byId::get) ?: (
                byPosition[track.startPositionMillis]?.takeUnless { it.id in used }
                    ?: byPosition[0L]?.takeIf { index == 0 && cues.isEmpty() && it.id !in used }
                )?.also { used.add(it.id) }
        }
        // Release the old positions before updating a group with shifted INDEX values.
        for ((segment, track) in segments.zip(matched)) {
            val position = segment.metadata.startPositionMillis
            if (track != null && track.startPositionMillis != position) {
                dao.setTrackStart(track.id, -track.startPositionMillis - 1)
            }
            val displaced = byPosition[position]?.takeUnless { it.id in used }
            if (displaced != null) dao.setTrackStart(displaced.id, -displaced.startPositionMillis - 1)
        }

        segments.zip(matched).map { (segment, track) ->
            val metadata = segment.metadata.copy(
                rawTags = segment.metadata.rawTags + TrackTagValue(CueTagNamespace, CueTrackNumberTag, segment.number.toString()),
            )
            val existing = track?.let { TrackCursor(it.id, it.addedAtEpochMillis) }
            val id = indexTrackMetadata(metadata, audioFileId, existing, keepSyncedLyrics = true)
            val displaced = byPosition[metadata.startPositionMillis]?.takeUnless { it.id in used }
            if (displaced != null) {
                mergeTrackInto(displaced, checkNotNull(dao.getTrack(id)))
                dao.deleteTrack(displaced.id)
            }
            id
        }
    }

    private suspend fun indexTrackMetadata(
        metadata: TrackMetadata,
        audioFileId: UUID,
        existing: TrackCursor?,
        keepSyncedLyrics: Boolean,
    ): UUID {
        val trackId = existing?.trackId ?: UUID.randomUUID()
        val track = metadata.toTrack(
            id = trackId,
            audioFileId = audioFileId,
            addedAtEpochMillis = existing?.addedAtEpochMillis ?: System.currentTimeMillis(),
        )
        val savedLyrics = if (keepSyncedLyrics && existing != null && track.synchronizedLyrics.isBlank()) {
            dao.getTrack(trackId)?.synchronizedLyrics.orEmpty()
        } else track.synchronizedLyrics
        dao.upsertTrack(track.copy(synchronizedLyrics = savedLyrics))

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
        return trackId
    }

    suspend fun removeAudioFile(uri: String): Boolean = dao.deleteAudioFile(uri) > 0

    private suspend fun indexAudioFile(
        metadata: TrackMetadata,
        aliases: List<String>,
        preferredUri: String,
    ): UUID {
        val exact = dao.findAudioFile(metadata.audioUri)
        val known = if (aliases.isEmpty()) emptyList() else dao.getFilesForAliases(aliases)
        val existing = known.firstOrNull() ?: exact
        if (existing != null && metadata.fileDetails == AudioFileDetails.Unknown) {
            return existing.id
        }
        if (existing != null) mergeFilesInto(existing, known + listOfNotNull(exact))
        val preferred = known.firstOrNull { it.uri == preferredUri }
        val audioFile = metadata.toAudioFile(existing?.id ?: UUID.randomUUID()).let { indexed ->
            if (preferred != null && preferred.uri != indexed.uri) {
                indexed.copy(
                    uri = preferred.uri,
                    sourceAuthority = preferred.sourceAuthority,
                    documentId = preferred.documentId,
                    relativePath = preferred.relativePath.ifBlank { indexed.relativePath },
                )
            } else indexed
        }
        if (audioFile != existing) {
            dao.upsertAudioFile(audioFile)
        }
        if (aliases.isNotEmpty()) dao.upsertAudioFileAliases(aliases.map { AudioFileAlias(it, audioFile.id) })
        return audioFile.id
    }

    private suspend fun mergeFilesInto(retained: AudioFile, candidates: List<AudioFile>) {
        for (duplicate in candidates.distinctBy(AudioFile::id)) {
            if (duplicate.id == retained.id) continue
            for (track in dao.getTracksForFile(duplicate.id)) {
                val overlapping = dao.findTrackCursor(retained.id, track.sourceStreamIndex, track.startPositionMillis)
                if (overlapping == null) {
                    dao.upsertTrack(track.copy(audioFileId = retained.id))
                } else {
                    mergeTrackInto(track, checkNotNull(dao.getTrack(overlapping.trackId)))
                }
            }
            dao.moveAudioFileAliases(duplicate.id, retained.id)
            dao.deleteAudioFileById(duplicate.id)
        }
    }

    private suspend fun mergeTrackInto(duplicate: Track, retained: Track) {
        val retainedTarget = dao.getTrackRedirect(retained.id)
        val duplicateTarget = dao.getTrackRedirect(duplicate.id)
        when {
            retainedTarget == duplicate.id -> {
                dao.deleteTrackRedirect(retained.id)
                mergeTrackState(duplicate, retained)
            }
            retainedTarget != null -> mergeTrackState(duplicate, checkNotNull(dao.getTrack(retainedTarget)))
            duplicateTarget != null && duplicateTarget != retained.id -> {
                mergeTrackState(retained, checkNotNull(dao.getTrack(duplicateTarget)))
                mergeTrackState(duplicate, checkNotNull(dao.getTrack(duplicateTarget)))
            }
            else -> mergeTrackState(duplicate, retained)
        }
    }

    private suspend fun mergeTrackState(duplicate: Track, retained: Track) {
        dao.upsertTrack(
            retained.copy(
                addedAtEpochMillis = minOf(retained.addedAtEpochMillis, duplicate.addedAtEpochMillis),
                lyrics = retained.lyrics.ifBlank { duplicate.lyrics },
                synchronizedLyrics = retained.synchronizedLyrics.ifBlank { duplicate.synchronizedLyrics },
            ),
        )
        val existing = dao.getPlaylistEntriesForTrack(retained.id).associateBy(PlaylistEntry::playlistId)
        val memberships = dao.getPlaylistEntriesForTrack(duplicate.id).map { entry ->
            val current = existing[entry.playlistId]
            entry.copy(trackId = retained.id, position = minOf(entry.position, current?.position ?: entry.position))
        }
        dao.updatePlaylistEntries(memberships)
        dao.clearPlaylistsForTrack(duplicate.id)
        val sourceState = dao.getTrackUserState(duplicate.id)
        if (sourceState != null) {
            dao.upsertTrackUserState(mergeUserState(retained.id, dao.getTrackUserState(retained.id), sourceState))
            dao.clearUserStateForTrack(duplicate.id)
        }
        dao.moveTrackRedirects(duplicate.id, retained.id)
        dao.upsertTrackRedirect(TrackRedirect(duplicate.id, retained.id))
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

private fun mergeUserState(
    id: UUID,
    retained: TrackUserState?,
    duplicate: TrackUserState,
): TrackUserState {
    if (retained == null) return duplicate.copy(trackId = id)
    val earliestPlay = listOf(retained.firstPlayedAtEpochMillis, duplicate.firstPlayedAtEpochMillis)
        .filter { it > 0 }.minOrNull() ?: 0
    val latestPlay = maxOf(retained.lastPlayedAtEpochMillis, duplicate.lastPlayedAtEpochMillis)
    return retained.copy(
        isFavorite = retained.isFavorite || duplicate.isFavorite,
        rating = retained.rating.takeIf { it > 0 } ?: duplicate.rating,
        playCount = retained.playCount.combineCount(duplicate.playCount),
        skipCount = retained.skipCount.combineCount(duplicate.skipCount),
        cumulativePlayedMillis = retained.cumulativePlayedMillis.combineCount(duplicate.cumulativePlayedMillis),
        firstPlayedAtEpochMillis = earliestPlay,
        lastPlayedAtEpochMillis = latestPlay,
        lastSkippedAtEpochMillis = maxOf(retained.lastSkippedAtEpochMillis, duplicate.lastSkippedAtEpochMillis),
        resumePositionMillis = if (duplicate.lastPlayedAtEpochMillis > retained.lastPlayedAtEpochMillis) {
            duplicate.resumePositionMillis
        } else retained.resumePositionMillis,
        notes = listOf(retained.notes, duplicate.notes).filter(String::isNotBlank).distinct().joinToString("\n\n"),
    )
}

private fun Long.combineCount(other: Long): Long = this + other.coerceAtMost(Long.MAX_VALUE - this)
