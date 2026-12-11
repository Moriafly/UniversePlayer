package com.moriafly.universeplayer.data.playback

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.moriafly.universeplayer.data.library.AudioFileChanged
import com.moriafly.universeplayer.data.library.LocalMusicImport
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.OriginalAudioBackupRetained
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.library.TagWriteAccessRequired
import com.moriafly.universeplayer.data.library.TrackTagEditor
import com.moriafly.universeplayer.data.library.audioFileStamp
import com.moriafly.universeplayer.data.library.fileStamp
import com.moriafly.universeplayer.playback.MeasuredReplayGain
import com.moriafly.universeplayer.playback.ReplayGainAdjustment
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal data class ReplayGainTagEntry(val song: Song, val adjustment: MeasuredReplayGain) {
    val uri: Uri get() = song.uri.toUri()
}

internal data class ReplayGainTagPlan(
    val entries: List<ReplayGainTagEntry>,
    val original: List<Song>,
    val unavailable: Int,
)

internal enum class ReplayGainTagOutcome { WRITTEN, UNCHANGED, ACCESS_REQUIRED, SKIPPED, REFRESH_FAILED, FAILED, BACKUP_RETAINED }

internal data class ReplayGainTagResult(val outcome: ReplayGainTagOutcome, val refreshedSong: Song? = null)

internal class ReplayGainTagBatch(
    context: Context,
    preferences: SharedPreferences,
    private val library: MusicLibraryRepository,
    private val importer: LocalMusicImport,
    private val editor: TrackTagEditor,
) {
    private val resolver = context.contentResolver
    private val catalog = ReplayGainCatalog(preferences)

    suspend fun saveTrack(song: Song, adjustment: ReplayGainAdjustment): Boolean = withContext(Dispatchers.IO) {
        val current = library.getSong(song.id) ?: return@withContext false
        if (!song.measuredSourceMatches(current)) return@withContext false
        if (current.fileStamp.isKnown && resolver.audioFileStamp(current.uri.toUri()) != current.fileStamp) {
            return@withContext false
        }
        catalog.saveTrack(current, adjustment)
        true
    }

    suspend fun prepareTrack(
        songs: List<Song>,
        measuredSong: Song,
        adjustment: ReplayGainAdjustment,
    ): ReplayGainTagPlan = withContext(Dispatchers.IO) {
        val current = songs.singleOrNull { it.id == measuredSong.id }
        val entry = current?.takeIf { song ->
            measuredSong.measuredSourceMatches(song) && !song.isCueTrack && song.playbackRange == null &&
                song.fileStamp.isKnown && songs.count { it.uri == song.uri } == 1 &&
                resolver.audioFileStamp(song.uri.toUri()) == song.fileStamp
        }?.let { ReplayGainTagEntry(it, MeasuredReplayGain(track = adjustment)) }
        ReplayGainTagPlan(listOfNotNull(entry), songs, unavailable = if (entry == null) 1 else 0)
    }

    suspend fun prepare(songs: List<Song>): ReplayGainTagPlan = withContext(Dispatchers.IO) {
        catalog.updateLibrary(songs)
        val fileUse = songs.groupingBy(Song::uri).eachCount()
        var unavailable = 0
        val entries = buildList {
            for (members in songs.groupBy(Song::albumId).values) {
                val measured = members.associateWith(catalog::adjustment)
                if (measured.values.none { it != null }) continue
                val validateAlbum = measured.values.any { it?.album != null }
                val verified = members.filterTo(hashSetOf()) { song ->
                    currentCoroutineContext().ensureActive()
                    (validateAlbum || measured[song] != null) && song.fileStamp.isKnown &&
                        resolver.audioFileStamp(song.uri.toUri()) == song.fileStamp
                }
                val validAlbum = verified.size == members.size
                for (song in members) {
                    val adjustment = measured[song] ?: continue
                    val usable = adjustment.copy(album = adjustment.album.takeIf { validAlbum })
                    if (song in verified && song.playbackRange == null && !song.isCueTrack &&
                        fileUse[song.uri] == 1 && (usable.track != null || usable.album != null)
                    ) {
                        add(ReplayGainTagEntry(song, usable))
                    } else {
                        unavailable++
                    }
                }
            }
        }
        ReplayGainTagPlan(entries, songs, unavailable)
    }

    suspend fun write(entry: ReplayGainTagEntry, target: Uri): ReplayGainTagResult {
        val current = library.getSong(entry.song.id) ?: return ReplayGainTagResult(ReplayGainTagOutcome.SKIPPED)
        if (current.id != entry.song.id || current.uri != entry.song.uri || current.fileStamp != entry.song.fileStamp ||
            current.isCueTrack || current.playbackRange != null || current.albumId != entry.song.albumId
        ) return ReplayGainTagResult(ReplayGainTagOutcome.SKIPPED)
        val track = library.getTrack(current.id) ?: return ReplayGainTagResult(ReplayGainTagOutcome.SKIPPED)
        val audio = library.getAudioFile(track.audioFileId) ?: return ReplayGainTagResult(ReplayGainTagOutcome.SKIPPED)
        var written = false
        return try {
            written = editor.writeReplayGain(entry.uri, target, audio.containerFormat, current.fileStamp, entry.adjustment)
            if (written) {
                importer.refreshEditedTrack(current.id)
                ReplayGainTagResult(ReplayGainTagOutcome.WRITTEN, library.getSong(current.id))
            } else {
                ReplayGainTagResult(ReplayGainTagOutcome.UNCHANGED)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: AudioFileChanged) {
            ReplayGainTagResult(ReplayGainTagOutcome.SKIPPED)
        } catch (_: TagWriteAccessRequired) {
            ReplayGainTagResult(ReplayGainTagOutcome.ACCESS_REQUIRED)
        } catch (_: OriginalAudioBackupRetained) {
            ReplayGainTagResult(ReplayGainTagOutcome.BACKUP_RETAINED)
        } catch (_: Exception) {
            ReplayGainTagResult(if (written) ReplayGainTagOutcome.REFRESH_FAILED else ReplayGainTagOutcome.FAILED)
        }
    }

    suspend fun albumsStillCurrent(
        plan: ReplayGainTagPlan,
        entries: List<ReplayGainTagEntry>,
        refreshed: Map<UUID, Song>,
    ): Set<UUID> = withContext(Dispatchers.IO) {
        val albums = entries.mapNotNullTo(hashSetOf()) { entry ->
            entry.song.albumId.takeIf { entry.adjustment.album != null }
        }
        if (albums.isEmpty()) return@withContext emptySet()
        val current = library.observeSongs().first().filter { it.albumId in albums }.groupBy(Song::albumId)
        plan.original.filter { it.albumId in albums }.groupBy(Song::albumId)
            .mapNotNullTo(hashSetOf()) { (album, original) ->
                currentCoroutineContext().ensureActive()
                val expected = original.associate { it.id to (refreshed[it.id] ?: it) }
                val members = current[album] ?: return@mapNotNullTo null
                album.takeIf {
                    members.size == expected.size && members.all { song ->
                        val source = expected[song.id] ?: return@all false
                        song.uri == source.uri && song.playbackRange == source.playbackRange && song.fileStamp == source.fileStamp &&
                            resolver.audioFileStamp(song.uri.toUri()) == source.fileStamp
                    }
                }
            }
    }

    suspend fun finish(plan: ReplayGainTagPlan, refreshed: Map<UUID, Song>) = withContext(Dispatchers.IO) {
        catalog.retainAfterTagWrites(plan.original, refreshed)
    }
}

private fun Song.measuredSourceMatches(current: Song): Boolean =
    id == current.id && uri == current.uri && playbackRange == current.playbackRange &&
        isCueTrack == current.isCueTrack && fileStamp == current.fileStamp &&
        (fileStamp.isKnown || artworkRevision == current.artworkRevision)

internal fun Uri.inReplayGainWriteTree(tree: Uri): Uri? {
    if (authority != tree.authority || !DocumentsContract.isTreeUri(tree)) return null
    return runCatching { DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(this)) }.getOrNull()
}
