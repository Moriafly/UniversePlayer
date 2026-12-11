package com.moriafly.universeplayer.data.library

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.ListeningSession
import com.moriafly.universeplayer.data.entity.ListeningSpan
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistSyncLink
import com.moriafly.universeplayer.data.entity.TrackUserState
import com.moriafly.universeplayer.data.metadata.AlbumTags
import com.moriafly.universeplayer.data.metadata.ArtistCreditRole
import com.moriafly.universeplayer.data.metadata.ArtistDetails
import com.moriafly.universeplayer.data.metadata.AudioCompression
import com.moriafly.universeplayer.data.metadata.AudioFileDetails
import com.moriafly.universeplayer.data.metadata.AudioFormat
import com.moriafly.universeplayer.data.metadata.GenreDetails
import com.moriafly.universeplayer.data.metadata.ReplayGain
import com.moriafly.universeplayer.data.metadata.TagState
import com.moriafly.universeplayer.data.metadata.TrackTags
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusicLibraryRepositoryTest {
    private lateinit var database: PlayerDatabase
    private lateinit var library: MusicLibraryRepository

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(
            context = context,
            klass = PlayerDatabase::class.java,
        ).build()
        library = MusicLibraryRepository(database)
    }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun detectsMatchingRecordingsAcrossFilesWithoutGroupingSeparateVersions() = runBlocking {
        val artist = credit("artist:example", "Example", "Example")
        val original = metadata("original.flac").copy(
            title = "Café",
            artists = listOf(artist),
            fileDetails = AudioFileDetails.Unknown.copy(displayName = "original.flac"),
        )
        val sameRecording = original.copy(
            audioUri = "content://library/document/other.mp3",
            title = "CAFE\u0301",
            durationMillis = 46_900,
            fileDetails = AudioFileDetails.Unknown.copy(displayName = "other.mp3"),
        )
        library.indexTrack(original)
        library.indexTrack(sameRecording)
        library.indexTrack(original.copy(audioUri = "content://library/document/live.flac", durationMillis = 54_000))
        library.indexTrack(original.copy(
            audioUri = "content://library/document/cover.flac",
            artists = listOf(credit("artist:other", "Other", "Other")),
        ))
        library.indexTrack(original.copy(title = "Interlude", startPositionMillis = 93_000))
        library.indexTrack(original.copy(title = "Interlude", startPositionMillis = 138_000))

        val group = findPossibleDuplicates(library.observeSongs().first()).single()
        assertEquals(listOf("original.flac", "other.mp3"), group.map(Song::fileName))
        assertEquals(listOf(45_000L, 46_900L), group.map(Song::durationMillis))
    }

    @Test
    fun cleaningCopiesPreservesRetainedTracksAndMovesUserReferencesAcrossRescans() = runBlocking {
        val sharedArtist = credit("artist:shared", "Shared", "Shared")
        val duplicate = metadata("duplicate-version.flac").copy(
            title = "Recording",
            artists = listOf(sharedArtist),
            genres = listOf(GenreMetadata("Removed-only genre", GenreDetails.Unknown)),
        )
        val first = library.indexTrack(duplicate)
        val keep = library.indexTrack(duplicate.copy(
            audioUri = "content://library/document/keep-version.wav",
            genres = emptyList(),
        ))
        val alsoKeep = library.indexTrack(duplicate.copy(
            audioUri = "content://library/document/alternate.flac",
            genres = emptyList(),
        ))
        val identity = checkNotNull(library.getTrack(first)).audioFileId
        library.toggleFavorite(first)
        library.setRating(first, 80)
        library.recordPlay(first)
        library.recordPlay(keep)
        val playlist = Playlist(UUID.randomUUID(), "Duplicates")
        library.createPlaylist(playlist, listOf(first, alsoKeep, keep))
        val session = ListeningSession(UUID.randomUUID(), first, duplicate.title, sharedArtist.name, "", null)
        val history = database.listeningHistoryDao()
        history.save(session, ListeningSpan(UUID.randomUUID(), session.id, 100, 200))

        val cleanup = DuplicateRemoval(setOf(first, keep, alsoKeep), setOf(keep, alsoKeep), keep)
        assertEquals(1, library.removeDuplicates(listOf(cleanup)))
        assertEquals(setOf(keep, alsoKeep), library.observeSongs().first().map(Song::id).toSet())
        assertEquals(setOf(keep, alsoKeep), library.getTracks(after = null, limit = 10).map { it.id }.toSet())
        val retained = library.observeSongs().first().single { it.id == keep }
        assertTrue(retained.isFavorite)
        assertEquals(80, retained.rating)
        assertEquals(2L, retained.playCount)
        assertEquals(listOf(keep, alsoKeep), library.getPlaylistEntries(playlist.id).map { it.trackId })
        assertEquals(keep, history.observe(0, 250).first().single().trackId)
        assertTrue(library.observeGenres().first().isEmpty())
        assertEquals(keep, library.resolveTrackId(first))
        assertEquals(duplicate.audioUri, library.getAudioFile(identity)?.uri)

        assertEquals(first, library.indexTrack(duplicate.copy(title = "Updated file tags")))
        assertEquals(setOf(keep, alsoKeep), library.observeSongs().first().map(Song::id).toSet())
        assertEquals(0, library.removeDuplicates(listOf(cleanup)))

        val followUp = DuplicateRemoval(setOf(keep, alsoKeep), setOf(alsoKeep), alsoKeep)
        assertEquals(1, library.removeDuplicates(listOf(followUp)))
        assertEquals(alsoKeep, library.resolveTrackId(first))
        assertEquals(alsoKeep, library.resolveTrackId(keep))
        assertEquals(listOf(alsoKeep), library.getPlaylistEntries(playlist.id).map { it.trackId })
        assertEquals(2L, library.observeSongs().first().single().playCount)
    }

    @Test
    fun staleGroupAbortsTheWholeBatchBeforeAnyVersionsAreRemoved() = runBlocking {
        val artist = credit("artist:batch", "Artist", "Artist")
        fun file(path: String, title: String) = metadata(path).copy(title = title, artists = listOf(artist))
        val first = library.indexTrack(file("a1.flac", "First"))
        val firstCopy = library.indexTrack(file("a2.flac", "First"))
        val second = library.indexTrack(file("b1.flac", "Second"))
        val secondCopy = library.indexTrack(file("b2.flac", "Second"))
        val requested = listOf(
            DuplicateRemoval(setOf(first, firstCopy), setOf(first), first),
            DuplicateRemoval(setOf(second, secondCopy), setOf(second), second),
        )
        library.indexTrack(file("b3.flac", "Second"))

        assertEquals(0, library.removeDuplicates(requested))
        assertEquals(5, library.observeSongs().first().size)
        assertTrue(library.observeTrackRedirects().first().isEmpty())
    }

    @Test
    fun reconcilingASecondUriForACleanedCopyDoesNotBringItBack() = runBlocking {
        val artist = credit("artist:alias-cleanup", "Artist", "Artist")
        val copy = metadata("first-copy.flac").copy(title = "Track", artists = listOf(artist))
        val selected = copy.copy(audioUri = "content://library/document/kept-version.flac")
        val removedId = library.indexTrack(copy, aliases = listOf(copy.audioUri))
        val selectedId = library.indexTrack(selected, aliases = listOf(selected.audioUri))
        val removedFile = checkNotNull(library.getTrack(removedId)).audioFileId
        library.removeDuplicates(listOf(DuplicateRemoval(setOf(removedId, selectedId), setOf(selectedId), selectedId)))

        val alias = copy.copy(audioUri = "content://library/document/second-uri.flac")
        val aliasId = library.indexTrack(alias, aliases = listOf(alias.audioUri))
        library.registerExistingFileAliases(removedFile, listOf(alias.audioUri))

        assertEquals(listOf(selectedId), library.observeSongs().first().map(Song::id))
        assertEquals(selectedId, library.resolveTrackId(removedId))
        assertEquals(selectedId, library.resolveTrackId(aliasId))
    }

    @Test
    fun recommendationsPreferArtworkThenHigherBitrate() = runBlocking {
        val artist = credit("artist:versions", "Artist", "Artist")
        suspend fun version(name: String, bitrate: Long) = library.indexTrack(metadata(name).copy(
            title = "Track",
            artists = listOf(artist),
            audioFormat = AudioFormat.Unknown.copy(bitRateBps = bitrate),
        ))
        val highest = version("highest.flac", 1_411_000)
        val covered = version("covered.mp3", 320_000)
        val low = version("low.mp3", 192_000)
        val recordings = library.observeSongs().first()
        assertEquals(highest, preferredDuplicate(recordings, emptySet()).id)
        assertEquals(covered, preferredDuplicate(recordings, setOf(covered, low)).id)
    }

    @Test
    fun songRatingCanBeChangedAndClearedWithoutChangingOtherUserState() = runBlocking {
        val id = library.indexTrack(metadata("rated.flac"))
        assertEquals(0, library.observeSongs().first().single().rating)

        library.toggleFavorite(id)
        library.recordPlay(id)
        library.setRating(id, 100)
        assertEquals(100, library.observeSongs().first().single().rating)

        library.setRating(id, 40)
        assertEquals(40, library.observeSongs().first().single().rating)

        library.setRating(id, 0)
        val song = library.observeSongs().first().single()
        assertEquals(0, song.rating)
        assertTrue(song.isFavorite)
        assertEquals(1L, song.playCount)
    }

    @Test
    fun distinguishesSameTitleReleasesAndCreditRolesWhileOrderingDiscs() = runBlocking {
        val compiler = credit(
            identityKey = "artist:compilation",
            name = "Various Artists",
            creditedName = "Various Artists",
        )
        val performer = credit(
            identityKey = "artist:shared-name-1",
            name = "Shared Name",
            creditedName = "Ｓｈａｒｅｄ Name",
        )
        val otherPerformer = performer.copy(
            identityKey = "artist:shared-name-2",
            creditedName = "Shared Name",
        )
        val album = AlbumMetadata(
            identityKey = "release:original",
            title = "Collection",
            releaseYear = 2001,
            artists = listOf(compiler),
            tags = AlbumTags.Unknown,
            replayGain = ReplayGain.Unknown,
        )
        val secondDisc = library.indexTrack(
            metadata("02.flac").copy(
                albumPlacement = placement(album = album, discNumber = 2, trackNumber = 1),
                artists = listOf(otherPerformer, performer),
            )
        )
        val firstDisc = library.indexTrack(
            metadata("01.flac").copy(
                albumPlacement = placement(album = album, discNumber = 1, trackNumber = 8),
                artists = listOf(performer),
            )
        )
        library.indexTrack(
            metadata("edition.flac").copy(
                albumPlacement = placement(
                    album = album.copy(identityKey = "release:second-pressing"),
                    discNumber = 1,
                    trackNumber = 1,
                ),
                artists = listOf(otherPerformer),
            )
        )

        val albums = library.observeAlbums().first()
        assertEquals(2, albums.size)
        val original = albums.single { it.identityKey == "release:original" }
        assertEquals(listOf(firstDisc, secondDisc), library.observeAlbumTracks(original.id).first().map { it.id })
        val credits = library.observeTrackArtists(secondDisc).first()
        assertEquals(listOf("Shared Name", "Ｓｈａｒｅｄ Name"), credits.map { it.creditedName })
        assertNotEquals(credits[0].artistId, credits[1].artistId)
        val albumArtist = library.observeAlbumArtists(original.id).first().single()
        assertEquals("Various Artists", albumArtist.creditedName)
        assertTrue(library.observeArtistTracks(albumArtist.artistId).first().isEmpty())
        assertEquals(albums, library.observeAlbumsByAlbumArtist(albumArtist.artistId).first())
        assertEquals(listOf(original), library.observeAlbumsByTrackArtist(credits[1].artistId).first())
        assertEquals(3, library.observeArtists().first().size)

        assertTrue(library.removeAudioFile(uri = "content://library/document/01.flac"))
        assertEquals(listOf(secondDisc), library.observeAlbumTracks(original.id).first().map { it.id })
        assertTrue(library.removeAudioFile(uri = "content://library/document/02.flac"))
        assertTrue(library.observeAlbumTracks(original.id).first().isEmpty())
        assertTrue(library.observeTrackArtists(secondDisc).first().isEmpty())
        assertEquals(listOf("release:second-pressing"), library.observeAlbums().first().map { it.identityKey })
        assertEquals(2, library.observeArtists().first().size)
    }

    @Test
    fun preservesTrackIdForReindexAndKeepsSegmentsAndGenresIndependent() = runBlocking {
        val first = metadata("sheet.flac").copy(
            genres = listOf(" Jazz ", "JAZZ", "Live").map { GenreMetadata(name = it, details = GenreDetails.Unknown) },
        )
        val second = first.copy(title = "Part two", startPositionMillis = 23_500, genres = emptyList())
        val firstWrite = async { library.indexTrack(first) }
        val repeatedWrite = async { library.indexTrack(first) }
        val firstId = firstWrite.await()
        assertEquals(firstId, repeatedWrite.await())
        val secondId = library.indexTrack(second)
        assertNotEquals(firstId, secondId)
        assertEquals(4, firstId.version())

        database.openHelper.writableDatabase.execSQL("UPDATE tracks SET addedAtEpochMillis = 1")
        val firstPage = library.getTracks(after = null, limit = 1).single()
        val nextPage = library.getTracks(after = firstPage.cursor(), limit = 1).single()
        assertEquals(setOf(firstId, secondId), setOf(firstPage.id, nextPage.id))
        assertTrue(library.getTracks(after = nextPage.cursor(), limit = 1).isEmpty())

        val genres = library.observeGenres().first()
        assertEquals(setOf("jazz", "live"), genres.map { it.normalizedName }.toSet())
        assertEquals(listOf(firstId), library.observeGenreTracks(genres.first().id).first().map { it.id })

        assertEquals(firstId, library.indexTrack(first.copy(title = "Updated", genres = emptyList())))
        assertTrue(library.observeGenres().first().isEmpty())
        assertEquals(1L, library.getTrack(firstId)?.addedAtEpochMillis)
        assertEquals(setOf("Updated", "Part two"), library.getTracks(after = null, limit = 10).map { it.title }.toSet())
        assertTrue(library.removeAudioFile(first.audioUri))
        assertFalse(library.removeAudioFile(first.audioUri))
        assertTrue(library.getTracks(after = null, limit = 10).isEmpty())
    }

    @Test
    fun reconcilingExistingAliasesPreservesPlaylistsAndUserState() = runBlocking {
        val retained = library.indexTrack(metadata("document.flac").copy(
            tags = TrackTags.Unknown.copy(synchronizedLyrics = "[00:01]Folder sidecar"),
        ))
        val duplicateMetadata = metadata("media.flac")
        val duplicate = library.indexTrack(duplicateMetadata)
        val differentSegment = library.indexTrack(duplicateMetadata.copy(startPositionMillis = 14_000))
        val otherFile = library.indexTrack(metadata("another.flac"))
        val retainedFile = checkNotNull(library.getTrack(retained)).audioFileId
        val duplicateFile = checkNotNull(library.getTrack(duplicate)).audioFileId
        library.recordPlay(retained)
        library.toggleFavorite(duplicate)
        library.recordPlay(duplicate)
        library.recordPlay(duplicate)
        val playlist = Playlist(UUID.randomUUID(), "Local mix")
        library.createPlaylist(playlist, listOf(duplicate))
        library.addToPlaylist(playlist.id, listOf(otherFile, retained))

        val sharedAlias = "content://media/external_primary/file/50?catalog=baseline"
        library.registerExistingFileAliases(retainedFile, listOf("content://library/document/document.flac", sharedAlias))
        library.registerExistingFileAliases(duplicateFile, listOf("content://library/document/media.flac", sharedAlias))

        assertEquals(setOf(retained, differentSegment, otherFile), library.observeSongs().first().map { it.id }.toSet())
        assertEquals(retained, library.resolveTrackId(duplicate))
        assertEquals(listOf(duplicate), library.getPreviousTrackIds(retained))
        assertEquals(retainedFile, library.getTrack(differentSegment)?.audioFileId)
        assertEquals(14_000L, library.getTrack(differentSegment)?.startPositionMillis)
        val state = checkNotNull(library.observeTrackUserState(retained).first())
        assertTrue(state.isFavorite)
        assertEquals(3L, state.playCount)
        assertEquals(listOf(retained, otherFile), library.observePlaylistEntries().first().map { it.trackId })
        assertEquals("[00:01]Folder sidecar", library.getTrack(retained)?.synchronizedLyrics)

        library.recordPlay(duplicate)
        assertEquals(4L, library.observeTrackUserState(retained).first()?.playCount)
    }

    @Test
    fun aliasesKeepTrackIdentityWhenPlaybackMovesToAnotherSource() = runBlocking {
        val sharedAlias = "content://media/external_primary/file/73?catalog=baseline"
        val document = metadata("folder.flac").copy(
            fileDetails = AudioFileDetails.Unknown.copy(displayName = "folder.flac", relativePath = "Music/One"),
            tags = TrackTags.Unknown.copy(synchronizedLyrics = "[00:01]Folder sidecar"),
        )
        val media = metadata("scan.flac").copy(
            fileDetails = AudioFileDetails.Unknown.copy(displayName = "scan.flac"),
        )
        val id = library.indexTrack(document, listOf(document.audioUri, sharedAlias))

        val aliases = listOf(media.audioUri, sharedAlias)
        assertEquals(id, library.indexTrack(media, aliases, preferredUri = document.audioUri, keepSyncedLyrics = true))
        assertEquals(document.audioUri, library.observeSongs().first().single().uri)
        assertEquals("Music/One", library.observeSongs().first().single().folder)
        assertEquals(id, library.indexTrack(media, aliases, preferredUri = media.audioUri, keepSyncedLyrics = true))
        assertEquals(media.audioUri, library.observeSongs().first().single().uri)
        assertEquals("[00:01]Folder sidecar", library.getTrack(id)?.synchronizedLyrics)
    }

    @Test
    fun reconnectingRestoredAudioKeepsTheOriginalTrackAndItsLibraryState() = runBlocking {
        val saved = metadata("saved.flac").copy(
            audioUri = "universe-library:fixture",
            title = "Title in backup",
            tags = TrackTags.Unknown.copy(synchronizedLyrics = "[00:01]Saved line"),
        )
        val trackId = library.indexTrack(saved)
        val fileId = checkNotNull(library.getTrack(trackId)).audioFileId
        val file = checkNotNull(library.getAudioFile(fileId))
        database.musicLibraryDao().upsertAudioFile(file.copy(reconnectSignature = "fixture-signature"))
        val playlist = Playlist(UUID.randomUUID(), "Saved playlist")
        library.createPlaylist(playlist, listOf(trackId))
        library.toggleFavorite(trackId)
        assertEquals(fileId, library.getFilesToReconnect("fixture-signature").single().id)

        val relocated = metadata("relocated.flac").copy(
            fileDetails = AudioFileDetails.Unknown.copy(displayName = "relocated.flac", relativePath = "New directory"),
        )
        assertEquals(trackId, library.reconnectAudioFile(fileId, relocated, listOf(relocated.audioUri)))

        val song = library.observeSongs().first().single()
        assertEquals(trackId, song.id)
        assertEquals("Title in backup", song.title)
        assertEquals(relocated.audioUri, song.uri)
        assertEquals("New directory", song.folder)
        assertTrue(song.isFavorite)
        assertEquals("[00:01]Saved line", library.getTrack(trackId)?.synchronizedLyrics)
        assertEquals(listOf(trackId), library.getPlaylistsWithEntries().single().trackIds)
        assertFalse(library.hasFilesToReconnect())
    }

    @Test
    fun playlistSyncChecksForConcurrentChangesAndRetainsDeletedPlaylistHistory() = runBlocking {
        val first = library.indexTrack(metadata("sync-first.flac"))
        val second = library.indexTrack(metadata("sync-second.flac"))
        val playlist = Playlist(UUID.randomUUID(), "Local order")
        library.createPlaylist(playlist, listOf(first, second))
        val original = library.getPlaylistsWithEntries().single()
        val link = PlaylistSyncLink(
            folderUri = "content://folder/tree/primary:Playlists",
            relativePath = "Local order.m3u8",
            documentId = "primary:Playlists/Local order.m3u8",
            playlistId = playlist.id,
            localRevision = original.revision,
            fileRevision = "original-file-revision",
        )
        library.savePlaylistSyncLink(link, previous = null)
        library.movePlaylistEntry(playlist.id, first, offset = 1)
        val reordered = library.getPlaylistsWithEntries().single()
        val incoming = PlaylistContents(playlist.copy(name = "Folder edit"), listOf(second))
        val moved = link.copy(
            relativePath = "Folder edit.m3u8",
            documentId = "primary:Playlists/Folder edit.m3u8",
            localRevision = incoming.revision,
            fileRevision = "new-file-revision",
        )
        assertFalse(library.applyPlaylistFromSync(original, incoming, moved, link))
        assertEquals(listOf(second, first), library.getPlaylistsWithEntries().single().trackIds)
        assertEquals(listOf(link), library.getPlaylistSyncLinks(link.folderUri))

        assertTrue(library.applyPlaylistFromSync(reordered, incoming, moved, link))
        assertEquals(incoming, library.getPlaylistsWithEntries().single())
        assertEquals(listOf(moved), library.getPlaylistSyncLinks(link.folderUri))
        library.deletePlaylist(playlist.id)
        assertTrue(library.getPlaylistsWithEntries().isEmpty())
        assertEquals(listOf(moved), library.getPlaylistSyncLinks(link.folderUri))
        assertEquals(setOf(first, second), library.observeSongs().first().map { it.id }.toSet())
    }

    @Test
    fun smartPlaylistUpdatesFromFavoritesAndGenreEditsWithoutManualEntries() = runBlocking {
        val genre = GenreMetadata("Jazz", GenreDetails.Unknown)
        val first = metadata("night.flac").copy(genres = listOf(genre))
        val jazz = library.indexTrack(first)
        val other = library.indexTrack(metadata("day.flac"))
        val manual = Playlist(UUID.randomUUID(), "Manual")
        library.createPlaylist(manual, listOf(other, jazz))
        val rules = SmartPlaylistRules(
            listOf(
                SmartPlaylistRule(SmartRuleField.FAVORITE),
                SmartPlaylistRule(SmartRuleField.GENRE, SmartRuleOperator.IS, "jazz"),
            ),
        )
        val smart = library.saveSmartPlaylist(null, "Evening jazz", rules)
        assertEquals(rules, library.observePlaylists().first().single { it.id == smart }.smartRules)
        assertEquals(listOf(manual.id), library.getPlaylistsWithEntries().map { it.playlist.id })
        assertTrue(library.getPlaylistEntries(smart).isEmpty())

        val snapshots = Channel<List<UUID>>(Channel.UNLIMITED)
        val watcher = launch {
            library.observeSmartPlaylist(rules).collect { songs -> snapshots.send(songs.map(Song::id)) }
        }
        try {
            assertTrue(withTimeout(5_000) { snapshots.receive() }.isEmpty())
            library.toggleFavorite(jazz)
            assertEquals(listOf(jazz), withTimeout(5_000) { snapshots.receive() })
            assertEquals(listOf(jazz), library.playlistContentsForExport(smart).trackIds)
            library.indexTrack(first.copy(genres = emptyList()))
            assertTrue(withTimeout(5_000) { snapshots.receive() }.isEmpty())
            assertEquals(listOf(other, jazz), library.playlistContentsForExport(manual.id).trackIds)
        } finally {
            watcher.cancel()
        }
    }

    @Test
    fun smartPlaylistCombinesListeningRulesSortsAndLimitsTheExport() = runBlocking {
        val quiet = library.indexTrack(metadata("quiet.flac").copy(durationMillis = 20_000))
        val long = library.indexTrack(metadata("long.flac").copy(durationMillis = 90_000))
        val favorite = library.indexTrack(metadata("favorite.flac").copy(durationMillis = 30_000))
        library.recordPlay(quiet)
        library.recordPlay(quiet)
        repeat(3) { library.recordPlay(long) }
        library.toggleFavorite(favorite)

        val rules = SmartPlaylistRules(
            listOf(
                SmartPlaylistRule(SmartRuleField.FAVORITE),
                SmartPlaylistRule(SmartRuleField.PLAY_COUNT, value = "2"),
            ),
            matchAny = true,
            order = SmartPlaylistOrder.PLAY_COUNT,
            descending = true,
            minutesLimit = 1,
        )
        val id = library.saveSmartPlaylist(null, "Short listens", rules)
        assertEquals(listOf(quiet, favorite), library.playlistContentsForExport(id).trackIds)
        val updated = rules.copy(trackLimit = 1)
        assertEquals(id, library.saveSmartPlaylist(id, "One track", updated))
        assertEquals(Playlist(id, "One track", updated), library.observePlaylists().first().single())
        assertEquals(listOf(quiet), library.playlistContentsForExport(id).trackIds)
        try {
            library.addToPlaylist(id, listOf(long))
            fail("A rule-based playlist must reject manual entries")
        } catch (_: IllegalArgumentException) {
            assertTrue(library.getPlaylistEntries(id).isEmpty())
        }
    }

    @Test
    fun smartPlaylistDateRulesIncludeTheCutoffAndTreatUnplayedTracksSeparately() = runBlocking {
        val first = library.indexTrack(metadata("cutoff.flac"))
        val second = library.indexTrack(metadata("old.flac"))
        val third = library.indexTrack(metadata("unplayed.flac"))
        val day = 86_400_000L
        val now = day * 40
        val songs = library.observeSongs().first().map { song ->
            song.copy(lastPlayedAtEpochMillis = when (song.id) {
                first -> now - day
                second -> now - day - 1
                else -> 0
            })
        }
        val rule = SmartPlaylistRule(SmartRuleField.LAST_PLAYED, value = "1")
        val recent = SmartPlaylistRules(listOf(rule))
        assertEquals(listOf(first), recent.evaluate(songs, emptyMap(), now).map(Song::id))
        val old = recent.copy(rules = listOf(rule.copy(operator = SmartRuleOperator.NOT_IN_LAST_DAYS)))
        assertEquals(setOf(second, third), old.evaluate(songs, emptyMap(), now).map(Song::id).toSet())
    }

    @Test
    fun failedCreditUpdateRollsBackTrackAndExistingCredits() = runBlocking {
        val artist = credit(identityKey = "artist:one", name = "Artist One", creditedName = "Artist One")
        val track = metadata("song.flac").copy(artists = listOf(artist))
        val trackId = library.indexTrack(track)
        database.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER fail_credit BEFORE INSERT ON track_artists
            WHEN NEW.creditedName = 'Reject this credit'
            BEGIN SELECT RAISE(ABORT, 'Rejected test credit'); END
            """.trimIndent()
        )

        try {
            library.indexTrack(
                track.copy(title = "Updated title", artists = listOf(artist.copy(creditedName = "Reject this credit")))
            )
            fail("The database should reject the new credit")
        } catch (_: SQLiteConstraintException) {
            assertEquals(track.title, library.getTracks(after = null, limit = 1).single().title)
            assertEquals("Artist One", library.observeTrackArtists(trackId).first().single().creditedName)
        }
    }

    @Test
    fun savesRichMetadataAndPreservesUserStateWhenReindexing() = runBlocking {
        val composer = credit(
            identityKey = "artist:composer",
            name = "Example Composer",
            creditedName = "E. Composer",
        ).copy(
            role = ArtistCreditRole.COMPOSER,
            instrument = "piano",
            joinPhrase = " feat. ",
            details = ArtistDetails.Unknown.copy(countryCode = "JP", wikidataId = "Q1234"),
        )
        val album = AlbumMetadata(
            identityKey = "release:limited",
            title = "Limited Release",
            releaseYear = 2025,
            artists = listOf(composer),
            tags = AlbumTags.Unknown.copy(
                edition = "Anniversary",
                releaseDate = "2025-05",
                catalogNumber = "LIB-25",
                barcode = "0012345678905",
                discTotal = 2,
            ),
            replayGain = ReplayGain.Unknown.copy(hasGain = true, gainDb = -5.5),
        )
        val input = metadata("performance.flac").copy(
            albumPlacement = placement(album = album, discNumber = 2, trackNumber = 1)
                .copy(printedTrackNumber = "B1", discTitle = "Live"),
            fileDetails = AudioFileDetails.Unknown.copy(
                containerFormat = "flac",
                mimeType = "audio/flac",
                sizeBytes = 25_000_000L,
                tagFormat = "Vorbis Comment",
            ),
            audioFormat = AudioFormat.Unknown.copy(
                codecName = "flac",
                compression = AudioCompression.LOSSLESS,
                sampleRateHz = 96_000,
                channelCount = 2,
                bitsPerSample = 24,
            ),
            tags = TrackTags.Unknown.copy(
                isrc = "USABC2500001",
                workTitle = "Suite",
                movementTitle = "Adagio",
                explicitContent = TagState.NO,
                synchronizedLyrics = "[00:02.00]Example",
            ),
            replayGain = ReplayGain.Unknown.copy(hasGain = true, hasPeak = true),
            artists = listOf(composer),
            genres = listOf(
                GenreMetadata(name = "Classical", details = GenreDetails.Unknown.copy(wikidataId = "Q9730"))
            ),
            rawTags = listOf(
                TrackTagValue(namespace = "VORBIS", name = "LABEL", value = "One"),
                TrackTagValue(namespace = "VORBIS", name = "LABEL", value = "Two"),
            ),
        )
        val trackId = library.indexTrack(input)
        val track = requireNotNull(library.getTrack(trackId))
        assertEquals(96_000, track.sampleRateHz)
        assertEquals(24, track.bitsPerSample)
        assertEquals(AudioCompression.LOSSLESS, track.compression)
        assertEquals("Adagio", track.movementTitle)
        assertEquals("[00:02.00]Example", track.synchronizedLyrics)
        assertEquals(TagState.NO, track.explicitContent)
        assertTrue(track.hasReplayGain)
        assertEquals(0.0, track.replayGainDb, 0.0)
        assertTrue(track.hasReplayGainPeak)
        assertEquals(0.0, track.replayGainPeak, 0.0)
        assertEquals(25_000_000L, library.getAudioFile(track.audioFileId)?.sizeBytes)
        assertEquals("B1", library.getAlbumPlacement(trackId)?.printedTrackNumber)
        val storedAlbum = library.observeAlbums().first().single()
        assertEquals("0012345678905", storedAlbum.barcode)
        assertEquals(-5.5, storedAlbum.replayGainDb, 0.0)
        assertTrue(library.observeAlbumsByAlbumArtist(library.observeArtists().first().single().id).first().isEmpty())
        assertEquals(ArtistCreditRole.COMPOSER, library.observeTrackArtists(trackId).first().single().role)
        assertEquals(" feat. ", library.observeTrackArtists(trackId).first().single().joinPhrase)
        assertEquals(listOf("One", "Two"), library.observeTrackTags(trackId).first().map { it.value })

        val state = TrackUserState(
            trackId = trackId,
            isFavorite = true,
            rating = 90,
            playCount = 12,
            skipCount = 3,
            cumulativePlayedMillis = 288_000,
            firstPlayedAtEpochMillis = 1_735_689_600_000,
            lastPlayedAtEpochMillis = 1_735_690_100_000,
            lastSkippedAtEpochMillis = 0,
            resumePositionMillis = 5_000,
            notes = "User notes",
        )
        library.saveTrackUserState(state)
        val secondStreamId = library.indexTrack(
            input.copy(sourceStreamIndex = 1, fileDetails = AudioFileDetails.Unknown)
        )
        assertNotEquals(trackId, secondStreamId)
        assertEquals(track.audioFileId, library.getTrack(secondStreamId)?.audioFileId)
        assertEquals(25_000_000L, library.getAudioFile(track.audioFileId)?.sizeBytes)
        assertEquals(trackId, library.indexTrack(input.copy(title = "Retagged", rawTags = emptyList())))
        assertEquals(state, library.observeTrackUserState(trackId).first())
        assertTrue(library.observeTrackTags(trackId).first().isEmpty())
        assertEquals(listOf("One", "Two"), library.observeTrackTags(secondStreamId).first().map { it.value })

        database.openHelper.readableDatabase.query("SELECT typeof(id), length(id), typeof(audioFileId) FROM tracks").use {
            assertTrue(it.moveToFirst())
            assertEquals("blob", it.getString(0))
            assertEquals(16, it.getInt(1))
            assertEquals("blob", it.getString(2))
        }
    }

    private fun credit(identityKey: String, name: String, creditedName: String) = ArtistCredit(
        identityKey = identityKey,
        name = name,
        creditedName = creditedName,
        role = ArtistCreditRole.PRIMARY,
        instrument = "",
        joinPhrase = "",
        details = ArtistDetails.Unknown,
    )

    private fun placement(album: AlbumMetadata, discNumber: Int, trackNumber: Int) = TrackAlbumPlacement(
        album = album,
        discNumber = discNumber,
        trackNumber = trackNumber,
        printedTrackNumber = "",
        discTitle = "",
    )

    private fun metadata(fileName: String) = TrackMetadata(
        audioUri = "content://library/document/$fileName",
        title = fileName,
        sourceStreamIndex = 0,
        startPositionMillis = 0,
        durationMillis = 45_000,
        fileDetails = AudioFileDetails.Unknown,
        audioFormat = AudioFormat.Unknown,
        tags = TrackTags.Unknown,
        replayGain = ReplayGain.Unknown,
        albumPlacement = null,
        artists = emptyList(),
        genres = emptyList(),
        rawTags = emptyList(),
    )
}
