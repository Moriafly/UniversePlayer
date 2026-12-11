package com.moriafly.universeplayer.data.library

import androidx.room.Dao
import androidx.room.Ignore
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.moriafly.universeplayer.data.entity.Album
import com.moriafly.universeplayer.data.entity.AlbumArtist
import com.moriafly.universeplayer.data.entity.AlbumRipLog
import com.moriafly.universeplayer.data.entity.AlbumTrack
import com.moriafly.universeplayer.data.entity.Artist
import com.moriafly.universeplayer.data.entity.AudioFile
import com.moriafly.universeplayer.data.entity.AudioFileAlias
import com.moriafly.universeplayer.data.entity.Genre
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistEntry
import com.moriafly.universeplayer.data.entity.PlaylistSyncLink
import com.moriafly.universeplayer.data.entity.Track
import com.moriafly.universeplayer.data.entity.TrackArtist
import com.moriafly.universeplayer.data.entity.TrackGenre
import com.moriafly.universeplayer.data.entity.TrackRedirect
import com.moriafly.universeplayer.data.entity.TrackTag
import com.moriafly.universeplayer.data.entity.TrackUserState
import com.moriafly.universeplayer.data.metadata.ArtistCreditRole
import com.moriafly.universeplayer.playback.PlaybackRange
import java.util.UUID
import kotlinx.coroutines.flow.Flow

private const val REDIRECTED_TRACK_IDS = "(SELECT oldTrackId FROM track_redirects)"

private const val TRACK_WITH_FILE = """
    SELECT tracks.id, tracks.title, audio_files.uri, tracks.sourceStreamIndex,
        tracks.startPositionMillis, tracks.durationMillis, tracks.addedAtEpochMillis
    FROM tracks
    JOIN audio_files ON audio_files.id = tracks.audioFileId
"""

private const val SONGS_WITH_USER_STATE = """
    SELECT tracks.id, tracks.title, audio_files.uri, audio_files.relativePath AS folder,
        COALESCE((
            SELECT GROUP_CONCAT(creditedName, ', ') FROM (
                SELECT creditedName FROM track_artists
                WHERE trackId = tracks.id ORDER BY position
            )
        ), '') AS artist,
        COALESCE(albums.title, '') AS album, albums.id AS albumId,
        COALESCE(album_tracks.trackNumber, 0) AS trackNumber,
        COALESCE(album_tracks.discNumber, 0) AS discNumber,
        tracks.durationMillis, tracks.startPositionMillis, tracks.addedAtEpochMillis, tracks.bitRateBps,
        COALESCE(track_user_state.isFavorite, 0) AS isFavorite,
        COALESCE(track_user_state.lastPlayedAtEpochMillis, 0) AS lastPlayedAtEpochMillis,
        COALESCE(track_user_state.playCount, 0) AS playCount,
        COALESCE(track_user_state.rating, 0) AS rating, audio_files.displayName AS fileName,
        EXISTS(SELECT 1 FROM track_tags
            WHERE trackId = tracks.id AND namespace = '$CueTagNamespace' AND name = '$CueTrackNumberTag') AS isCueTrack,
        audio_files.scannedAtEpochMillis AS artworkRevision,
        audio_files.modifiedAtEpochMillis AS fileModifiedAtMillis, audio_files.sizeBytes AS fileSizeBytes
    FROM tracks
    JOIN audio_files ON audio_files.id = tracks.audioFileId
    LEFT JOIN album_tracks ON album_tracks.trackId = tracks.id
    LEFT JOIN albums ON albums.id = album_tracks.albumId
    LEFT JOIN track_user_state ON track_user_state.trackId = tracks.id
    WHERE tracks.id NOT IN $REDIRECTED_TRACK_IDS
"""

private const val SONGS_BY_TITLE = "$SONGS_WITH_USER_STATE ORDER BY tracks.title COLLATE NOCASE, tracks.id"

private const val SONG_GENRES = """
    SELECT track_genres.trackId, genres.name
    FROM track_genres JOIN genres ON genres.id = track_genres.genreId
    WHERE track_genres.trackId NOT IN $REDIRECTED_TRACK_IDS
"""

internal data class SongGenre(val trackId: UUID, val name: String)

internal data class Song(
    val id: UUID,
    val title: String,
    val uri: String,
    val folder: String,
    val artist: String,
    val album: String,
    val albumId: UUID?,
    val trackNumber: Int,
    val discNumber: Int,
    val durationMillis: Long,
    val startPositionMillis: Long,
    val addedAtEpochMillis: Long,
    val isFavorite: Boolean,
    val lastPlayedAtEpochMillis: Long,
    val playCount: Long,
    val artworkRevision: Long,
    val rating: Int = 0,
    val fileName: String = "",
    val isCueTrack: Boolean = false,
    val bitRateBps: Long = 0,
    val fileModifiedAtMillis: Long = 0,
    val fileSizeBytes: Long = 0,
) {
    @field:Ignore
    val playbackRange: PlaybackRange? = if (durationMillis > 0 && (isCueTrack || startPositionMillis > 0)) {
        PlaybackRange(startPositionMillis, startPositionMillis + durationMillis)
    } else null
}

internal data class LibraryTrack(
    val id: UUID,
    val title: String,
    val uri: String,
    val sourceStreamIndex: Int,
    val startPositionMillis: Long,
    val durationMillis: Long,
    val addedAtEpochMillis: Long,
) {
    fun cursor() = TrackCursor(trackId = id, addedAtEpochMillis = addedAtEpochMillis)
}

internal data class TrackCursor(
    val trackId: UUID,
    val addedAtEpochMillis: Long,
)

internal data class IndexedCueTrack(val trackId: UUID, val number: Int)

internal data class LibraryArtistCredit(
    val artistId: UUID,
    val creditedName: String,
    val role: ArtistCreditRole,
    val instrument: String,
    val joinPhrase: String,
)

@Dao
internal interface MusicLibraryDao {
    @Query(SONGS_BY_TITLE)
    fun observeSongs(): Flow<List<Song>>

    @Query("$SONGS_WITH_USER_STATE AND tracks.id = :id")
    suspend fun getSong(id: UUID): Song?

    @Query("SELECT * FROM album_rip_logs WHERE albumId = :albumId ORDER BY fileName COLLATE NOCASE, sourceUri")
    fun observeRipLogs(albumId: UUID): Flow<List<AlbumRipLog>>

    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM album_rip_logs WHERE albumId = :albumId AND text = :text AND sourceUri != :sourceUri)
        """,
    )
    suspend fun hasIdenticalRipLog(albumId: UUID, text: String, sourceUri: String): Boolean

    @Upsert
    suspend fun upsertRipLog(log: AlbumRipLog)

    @Query(
        """
        SELECT albums.id AS albumId, albums.title, audio_files.displayName AS fileName,
            COALESCE((
                SELECT artists.name FROM album_artists JOIN artists ON artists.id = album_artists.artistId
                WHERE album_artists.albumId = albums.id ORDER BY album_artists.position LIMIT 1
            ), '') AS artist
        FROM tracks
        JOIN audio_files ON audio_files.id = tracks.audioFileId
        JOIN album_tracks ON album_tracks.trackId = tracks.id
        JOIN albums ON albums.id = album_tracks.albumId
        WHERE tracks.id IN (:trackIds) AND tracks.id NOT IN $REDIRECTED_TRACK_IDS
        """,
    )
    suspend fun getRipLogCandidates(trackIds: List<UUID>): List<RipLogCandidate>

    @Query(SONGS_BY_TITLE)
    suspend fun getSongs(): List<Song>

    @Query(SONG_GENRES)
    fun observeSongGenres(): Flow<List<SongGenre>>

    @Query(SONG_GENRES)
    suspend fun getSongGenres(): List<SongGenre>

    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE, id")
    fun observePlaylists(): Flow<List<Playlist>>

    @Query("SELECT * FROM playlists WHERE smartRules IS NULL ORDER BY name COLLATE NOCASE, id")
    suspend fun getManualPlaylists(): List<Playlist>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun getPlaylist(id: UUID): Playlist?

    @Query("SELECT * FROM playlist_entries ORDER BY position, trackId")
    fun observePlaylistEntries(): Flow<List<PlaylistEntry>>

    @Query("SELECT * FROM playlist_entries ORDER BY position, trackId")
    suspend fun getAllPlaylistEntries(): List<PlaylistEntry>

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position, trackId")
    suspend fun getPlaylistEntries(playlistId: UUID): List<PlaylistEntry>

    @Query("DELETE FROM playlist_entries WHERE playlistId = :id")
    suspend fun removeAllPlaylistEntries(id: UUID)

    @Query("SELECT * FROM playlist_sync_links WHERE folderUri = :folderUri")
    suspend fun getPlaylistSyncLinks(folderUri: String): List<PlaylistSyncLink>

    @Upsert
    suspend fun savePlaylistSyncLink(link: PlaylistSyncLink)

    @Query("DELETE FROM playlist_sync_links WHERE folderUri = :folderUri AND relativePath = :path")
    suspend fun removePlaylistSyncLink(folderUri: String, path: String)

    @Upsert
    suspend fun updatePlaylistEntries(entries: List<PlaylistEntry>)

    @Upsert
    suspend fun savePlaylist(playlist: Playlist)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: UUID)

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_entries WHERE playlistId = :id")
    suspend fun nextPlaylistPosition(id: UUID): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addPlaylistEntry(entry: PlaylistEntry)

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removePlaylistEntry(playlistId: UUID, trackId: UUID)

    @Query("SELECT * FROM track_user_state WHERE trackId = :id")
    suspend fun getTrackUserState(id: UUID): TrackUserState?

    @Query("$TRACK_WITH_FILE WHERE tracks.id NOT IN $REDIRECTED_TRACK_IDS ORDER BY tracks.addedAtEpochMillis, tracks.id LIMIT :limit")
    suspend fun getTracks(limit: Int): List<LibraryTrack>

    @Query(
        """
        $TRACK_WITH_FILE
        WHERE (tracks.addedAtEpochMillis, tracks.id) > (:addedAtEpochMillis, :trackId)
            AND tracks.id NOT IN $REDIRECTED_TRACK_IDS
        ORDER BY tracks.addedAtEpochMillis, tracks.id
        LIMIT :limit
        """
    )
    suspend fun getTracksAfter(addedAtEpochMillis: Long, trackId: UUID, limit: Int): List<LibraryTrack>

    @Query("SELECT * FROM tracks WHERE id = :trackId")
    suspend fun getTrack(trackId: UUID): Track?

    @Query("SELECT * FROM audio_files WHERE id = :audioFileId")
    suspend fun getAudioFile(audioFileId: UUID): AudioFile?

    @Query("SELECT * FROM album_tracks WHERE trackId = :trackId")
    suspend fun getAlbumPlacement(trackId: UUID): AlbumTrack?

    @Query(
        """
        SELECT albums.* FROM albums
        WHERE EXISTS (SELECT 1 FROM album_tracks WHERE albumId = albums.id AND trackId NOT IN $REDIRECTED_TRACK_IDS)
        ORDER BY title COLLATE NOCASE, id
        """
    )
    fun observeAlbums(): Flow<List<Album>>

    @Query(
        """
        SELECT artists.* FROM artists
        WHERE EXISTS (SELECT 1 FROM track_artists WHERE artistId = artists.id AND trackId NOT IN $REDIRECTED_TRACK_IDS)
            OR EXISTS (
                SELECT 1 FROM album_artists
                JOIN album_tracks USING (albumId)
                WHERE artistId = artists.id AND album_tracks.trackId NOT IN $REDIRECTED_TRACK_IDS
            )
        ORDER BY name COLLATE NOCASE, id
        """
    )
    fun observeArtists(): Flow<List<Artist>>

    @Query(
        """
        SELECT genres.* FROM genres
        WHERE EXISTS (SELECT 1 FROM track_genres WHERE genreId = genres.id AND trackId NOT IN $REDIRECTED_TRACK_IDS)
        ORDER BY name COLLATE NOCASE, id
        """
    )
    fun observeGenres(): Flow<List<Genre>>

    @Query(
        """
        $TRACK_WITH_FILE
        JOIN album_tracks ON album_tracks.trackId = tracks.id
        WHERE album_tracks.albumId = :albumId AND tracks.id NOT IN $REDIRECTED_TRACK_IDS
        ORDER BY album_tracks.discNumber, album_tracks.trackNumber, album_tracks.trackId
        """
    )
    fun observeAlbumTracks(albumId: UUID): Flow<List<LibraryTrack>>

    @Query(
        """
        SELECT albums.* FROM albums
        WHERE albums.id IN (
            SELECT albumId FROM album_artists WHERE artistId = :artistId AND role IN ('PRIMARY', 'FEATURED')
        )
          AND EXISTS (SELECT 1 FROM album_tracks WHERE albumId = albums.id AND trackId NOT IN $REDIRECTED_TRACK_IDS)
        ORDER BY title COLLATE NOCASE, id
        """
    )
    fun observeAlbumsByAlbumArtist(artistId: UUID): Flow<List<Album>>

    @Query(
        """
        SELECT albums.* FROM albums
        WHERE albums.id IN (
            SELECT album_tracks.albumId FROM track_artists
            JOIN album_tracks USING (trackId)
            WHERE track_artists.artistId = :artistId AND track_artists.trackId NOT IN $REDIRECTED_TRACK_IDS
        )
        ORDER BY title COLLATE NOCASE, id
        """
    )
    fun observeAlbumsByTrackArtist(artistId: UUID): Flow<List<Album>>

    @Query(
        """
        $TRACK_WITH_FILE
        WHERE tracks.id IN (SELECT trackId FROM track_artists WHERE artistId = :artistId)
            AND tracks.id NOT IN $REDIRECTED_TRACK_IDS
        ORDER BY tracks.addedAtEpochMillis, tracks.id
        """
    )
    fun observeArtistTracks(artistId: UUID): Flow<List<LibraryTrack>>

    @Query(
        """
        $TRACK_WITH_FILE
        JOIN track_genres ON track_genres.trackId = tracks.id
        WHERE track_genres.genreId = :genreId AND tracks.id NOT IN $REDIRECTED_TRACK_IDS
        ORDER BY tracks.addedAtEpochMillis, tracks.id
        """
    )
    fun observeGenreTracks(genreId: UUID): Flow<List<LibraryTrack>>

    @Query("SELECT artistId, creditedName, role, instrument, joinPhrase FROM track_artists WHERE trackId = :trackId ORDER BY position")
    fun observeTrackArtists(trackId: UUID): Flow<List<LibraryArtistCredit>>

    @Query("SELECT artistId, creditedName, role, instrument, joinPhrase FROM album_artists WHERE albumId = :albumId ORDER BY position")
    fun observeAlbumArtists(albumId: UUID): Flow<List<LibraryArtistCredit>>

    @Query("SELECT * FROM track_tags WHERE trackId = :trackId ORDER BY position")
    fun observeTrackTags(trackId: UUID): Flow<List<TrackTag>>

    @Query("SELECT * FROM track_user_state WHERE trackId = :trackId")
    fun observeTrackUserState(trackId: UUID): Flow<TrackUserState?>

    @Query("SELECT * FROM audio_files WHERE uri = :uri")
    suspend fun findAudioFile(uri: String): AudioFile?

    @Query(
        """
        SELECT * FROM audio_files
        WHERE id NOT IN (SELECT audioFileId FROM audio_file_aliases)
        ORDER BY (SELECT MIN(addedAtEpochMillis) FROM tracks WHERE audioFileId = audio_files.id), id
        """,
    )
    suspend fun getFilesWithoutAliases(): List<AudioFile>

    @Query(
        """
        SELECT * FROM audio_files
        WHERE id IN (SELECT audioFileId FROM audio_file_aliases WHERE uri IN (:uris))
        ORDER BY (SELECT MIN(addedAtEpochMillis) FROM tracks WHERE audioFileId = audio_files.id), id
        """,
    )
    suspend fun getFilesForAliases(uris: List<String>): List<AudioFile>

    @Query(
        """
        SELECT COUNT(*) FROM audio_files
        WHERE uri LIKE 'universe-library:%'
            AND EXISTS (
                SELECT 1 FROM tracks WHERE tracks.audioFileId = audio_files.id AND tracks.id NOT IN $REDIRECTED_TRACK_IDS
            )
        """,
    )
    fun observeFilesToReconnect(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM audio_files WHERE uri LIKE 'universe-library:%' AND reconnectSignature != '')")
    suspend fun hasFilesToReconnect(): Boolean

    @Query("SELECT * FROM audio_files WHERE reconnectSignature = :signature AND uri LIKE 'universe-library:%'")
    suspend fun getFilesToReconnect(signature: String): List<AudioFile>

    @Upsert
    suspend fun upsertAudioFileAliases(aliases: List<AudioFileAlias>)

    @Query("UPDATE audio_file_aliases SET audioFileId = :target WHERE audioFileId = :source")
    suspend fun moveAudioFileAliases(source: UUID, target: UUID)

    @Query("SELECT * FROM tracks WHERE audioFileId = :audioFileId ORDER BY addedAtEpochMillis, id")
    suspend fun getTracksForFile(audioFileId: UUID): List<Track>

    @Query(
        """
        SELECT tracks.id AS trackId, CAST(track_tags.value AS INTEGER) AS number
        FROM tracks JOIN track_tags ON track_tags.trackId = tracks.id
        WHERE tracks.audioFileId = :audioFileId AND track_tags.namespace = '$CueTagNamespace'
            AND track_tags.name = '$CueTrackNumberTag'
        ORDER BY tracks.startPositionMillis
        """,
    )
    suspend fun getCueTracksForFile(audioFileId: UUID): List<IndexedCueTrack>

    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM track_tags
            WHERE trackId = :id AND namespace = '$CueTagNamespace' AND name = '$CueTrackNumberTag')
        """,
    )
    suspend fun isCueTrack(id: UUID): Boolean

    @Query("UPDATE tracks SET startPositionMillis = :start WHERE id = :id")
    suspend fun setTrackStart(id: UUID, start: Long)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun deleteTrack(id: UUID)

    @Query("SELECT * FROM playlist_entries WHERE trackId = :trackId")
    suspend fun getPlaylistEntriesForTrack(trackId: UUID): List<PlaylistEntry>

    @Query("DELETE FROM playlist_entries WHERE trackId = :trackId")
    suspend fun clearPlaylistsForTrack(trackId: UUID)

    @Query("DELETE FROM track_user_state WHERE trackId = :trackId")
    suspend fun clearUserStateForTrack(trackId: UUID)

    @Query("SELECT trackId FROM track_redirects WHERE oldTrackId = :id")
    suspend fun getTrackRedirect(id: UUID): UUID?

    @Query("SELECT oldTrackId FROM track_redirects WHERE trackId = :id ORDER BY oldTrackId")
    suspend fun getPreviousTrackIds(id: UUID): List<UUID>

    @Query("SELECT * FROM track_redirects")
    fun observeTrackRedirects(): Flow<List<TrackRedirect>>

    @Upsert
    suspend fun upsertTrackRedirect(redirect: TrackRedirect)

    @Query("DELETE FROM track_redirects WHERE oldTrackId = :id")
    suspend fun deleteTrackRedirect(id: UUID)

    @Query("UPDATE track_redirects SET trackId = :target WHERE trackId = :source")
    suspend fun moveTrackRedirects(source: UUID, target: UUID)

    @Query("DELETE FROM audio_files WHERE id = :id")
    suspend fun deleteAudioFileById(id: UUID)

    @Query(
        """
        SELECT id AS trackId, addedAtEpochMillis FROM tracks
        WHERE audioFileId = :audioFileId AND sourceStreamIndex = :sourceStreamIndex
            AND startPositionMillis = :startPositionMillis
        """
    )
    suspend fun findTrackCursor(audioFileId: UUID, sourceStreamIndex: Int, startPositionMillis: Long): TrackCursor?

    @Query("SELECT id FROM albums WHERE identityKey = :identityKey")
    suspend fun findAlbumId(identityKey: String): UUID?

    @Query("SELECT * FROM artists WHERE identityKey = :identityKey")
    suspend fun findArtist(identityKey: String): Artist?

    @Query("SELECT * FROM genres WHERE normalizedName = :normalizedName")
    suspend fun findGenre(normalizedName: String): Genre?

    @Upsert
    suspend fun upsertAudioFile(audioFile: AudioFile)

    @Upsert
    suspend fun upsertTrack(track: Track)

    @Upsert
    suspend fun upsertAlbum(album: Album)

    @Upsert
    suspend fun upsertArtist(artist: Artist)

    @Upsert
    suspend fun upsertGenre(genre: Genre)

    @Upsert
    suspend fun upsertAlbumTrack(albumTrack: AlbumTrack)

    @Upsert
    suspend fun upsertTrackUserState(state: TrackUserState)

    @Insert
    suspend fun insertTrackArtists(trackArtists: List<TrackArtist>)

    @Insert
    suspend fun insertAlbumArtists(albumArtists: List<AlbumArtist>)

    @Insert
    suspend fun insertTrackGenres(trackGenres: List<TrackGenre>)

    @Insert
    suspend fun insertTrackTags(trackTags: List<TrackTag>)

    @Query("DELETE FROM album_tracks WHERE trackId = :trackId")
    suspend fun deleteAlbumTrack(trackId: UUID)

    @Query("DELETE FROM track_artists WHERE trackId = :trackId")
    suspend fun deleteTrackArtists(trackId: UUID)

    @Query("DELETE FROM album_artists WHERE albumId = :albumId")
    suspend fun deleteAlbumArtists(albumId: UUID)

    @Query("DELETE FROM track_genres WHERE trackId = :trackId")
    suspend fun deleteTrackGenres(trackId: UUID)

    @Query("DELETE FROM track_tags WHERE trackId = :trackId")
    suspend fun deleteTrackTags(trackId: UUID)

    @Query("DELETE FROM audio_files WHERE uri = :uri")
    suspend fun deleteAudioFile(uri: String): Int
}
