package com.moriafly.universeplayer.data.library

import android.content.Context
import android.content.ContentUris
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.moriafly.universeplayer.data.metadata.AlbumTags
import com.moriafly.universeplayer.data.metadata.ArtistCreditRole
import com.moriafly.universeplayer.data.metadata.ArtistDetails
import com.moriafly.universeplayer.data.metadata.AudioFileDetails
import com.moriafly.universeplayer.data.metadata.AudioFormat
import com.moriafly.universeplayer.data.metadata.GenreDetails
import com.moriafly.universeplayer.data.metadata.ReplayGain
import com.moriafly.universeplayer.data.metadata.TrackTags
import com.moriafly.universeplayer.playback.inspectAudioFile
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class LocalMusicImport(
    private val context: Context,
    private val library: MusicLibraryRepository,
) {
    private val resolver = context.contentResolver
    private val fileIdentity = LocalAudioIdentity(context)

    suspend fun reconcileFileAliases() = withContext(Dispatchers.IO) {
        for (file in library.getFilesWithoutAliases()) {
            ensureActive()
            if (file.uri.startsWith(UnavailableAudioPrefix)) continue
            val aliases = fileIdentity.aliasesFor(file.uri.toUri())
            library.registerExistingFileAliases(file.id, aliases)
        }
    }

    fun keepReadAccess(uri: Uri) {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    suspend fun files(uris: List<Uri>): ImportResult = withContext(Dispatchers.IO) {
        val sources = uris.distinct().map { uri ->
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            AudioSource(uri, name ?: uri.lastPathSegment.orEmpty())
        }
        import(sources)
    }

    suspend fun device(): ImportResult = withContext(Dispatchers.IO) {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val sources = resolver.query(
            collection,
            arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.RELATIVE_PATH),
            null,
            null,
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(AudioSource(
                        ContentUris.withAppendedId(collection, cursor.getLong(0)),
                        cursor.getString(1).orEmpty(),
                        cursor.getString(2).orEmpty().trimEnd('/'),
                    ))
                }
            }
        }.orEmpty()
        import(sources)
    }

    suspend fun folder(tree: Uri): ImportResult = withContext(Dispatchers.IO) {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val pending = ArrayDeque<Pair<String, String>>()
        val visited = mutableSetOf<String>()
        pending.add(root to root.substringAfterLast(':').substringAfterLast('/'))
        var result = ImportResult()
        while (pending.isNotEmpty()) {
            ensureActive()
            val (id, folder) = pending.removeFirst()
            if (!visited.add(id)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val documents = resolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null, null, null,
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
                    }
                }
            }.orEmpty()
            val lyrics = documents
                .filter { (_, name, _) -> name.substringAfterLast('.').lowercase(Locale.ROOT) in lyricExtensions }
                .sortedBy { (_, name, _) -> lyricExtensions.indexOf(name.substringAfterLast('.').lowercase(Locale.ROOT)) }
                .associate { (document, name, _) ->
                    name.substringBeforeLast('.').lowercase(Locale.ROOT) to
                        DocumentsContract.buildDocumentUriUsingTree(tree, document)
                }
            val sources = buildList {
                for ((document, name, type) in documents) {
                    if (type == DocumentsContract.Document.MIME_TYPE_DIR) {
                        pending.add(document to listOf(folder, name).filter { it.isNotBlank() }.joinToString("/"))
                    } else if (type.startsWith("audio/") || name.substringAfterLast('.').lowercase(Locale.ROOT) in audioExtensions) {
                        add(AudioSource(
                            DocumentsContract.buildDocumentUriUsingTree(tree, document),
                            name,
                            folder,
                            lyrics[name.substringBeforeLast('.').lowercase(Locale.ROOT)],
                        ))
                    }
                }
            }
            val imported = import(sources)
            result = ImportResult(result.imported + imported.imported, result.failed + imported.failed)
        }
        result
    }

    suspend fun refreshEditedTrack(id: UUID) = withContext(Dispatchers.IO) {
        val track = checkNotNull(library.getTrack(id))
        val file = checkNotNull(library.getAudioFile(track.audioFileId))
        val metadata = metadata(AudioSource(file.uri.toUri(), file.displayName, file.relativePath))
        val refresh = metadata.copy(
            sourceStreamIndex = track.sourceStreamIndex,
            startPositionMillis = track.startPositionMillis,
            durationMillis = if (track.startPositionMillis == 0L) metadata.durationMillis else track.durationMillis,
            tags = metadata.tags.copy(synchronizedLyrics = track.synchronizedLyrics),
        )
        check(library.indexTrack(refresh) == track.id)
    }

    suspend fun playlistEntry(uri: Uri, name: String, folder: String): UUID? = withContext(Dispatchers.IO) {
        try {
            index(AudioSource(uri, name, folder))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun import(sources: List<AudioSource>): ImportResult {
        var imported = 0
        val reconnect = library.hasFilesToReconnect()
        for (source in sources) {
            try {
                index(source, reconnect)
                imported++
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A malformed or inaccessible file should not interrupt the rest of the scan.
            }
        }
        return ImportResult(imported, sources.size - imported)
    }

    private suspend fun index(source: AudioSource, reconnect: Boolean = false): UUID {
        val metadata = metadata(source)
        val aliases = fileIdentity.aliasesFor(source.uri)
        val known = library.getFilesForAliases(aliases)
        if (reconnect && known.isEmpty()) {
            val signature = fileIdentity.reconnectSignature(source.uri)
            if (signature != null) {
                val matches = library.getFilesToReconnect(signature)
                val file = matches.singleOrNull { it.relativePath == metadata.fileDetails.relativePath }
                    ?: matches.singleOrNull()
                if (file != null) {
                    library.reconnectAudioFile(file.id, metadata, aliases)?.let { return it }
                }
            }
        }
        val preferred = known.firstOrNull { it.uri == metadata.audioUri || fileIdentity.canRead(it.uri.toUri()) }
        return library.indexTrack(
            metadata = metadata,
            aliases = aliases,
            preferredUri = preferred?.uri ?: metadata.audioUri,
            keepSyncedLyrics = source.lyrics == null,
        )
    }

    private suspend fun metadata(source: AudioSource): TrackMetadata {
        fun MediaMetadataRetriever.tag(key: Int) = extractMetadata(key)?.trim().orEmpty()

        val info = inspectAudioFile(resolver, source.uri, nativeTagNames)
        val tags = runCatching {
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(context, source.uri)
                with(retriever) {
                    FileTags(
                        title = tag(MediaMetadataRetriever.METADATA_KEY_TITLE),
                        artist = tag(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                        album = tag(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                        albumArtist = tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                        genre = tag(MediaMetadataRetriever.METADATA_KEY_GENRE),
                        year = tag(MediaMetadataRetriever.METADATA_KEY_YEAR),
                        track = tag(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                        disc = tag(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
                        bitRate = tag(MediaMetadataRetriever.METADATA_KEY_BITRATE),
                    )
                }
            }
        }.getOrDefault(FileTags()).let { platform ->
            fun tag(name: String, fallback: String) = info.tags[name]?.trim().takeUnless { it.isNullOrEmpty() } ?: fallback
            platform.copy(
                title = tag("title", platform.title),
                artist = tag("artist", platform.artist),
                album = tag("album", platform.album),
                albumArtist = tag("album_artist", platform.albumArtist),
                genre = tag("genre", platform.genre),
                year = tag("date", platform.year),
                track = tag("track", platform.track),
                disc = tag("disc", platform.disc),
            )
        }
        val album = tags.album.takeIf { it.isNotBlank() }?.let { name ->
            val artist = tags.albumArtist.ifBlank { tags.artist }
            val release = tags.year.take(4).toIntOrNull()?.coerceAtLeast(0) ?: 0
            TrackAlbumPlacement(
                album = AlbumMetadata(
                    identityKey = listOf(name, artist, release.toString()).joinToString("\u0000") { it.identity() },
                    title = name,
                    releaseYear = release,
                    artists = listOfNotNull(credit(artist)),
                    tags = AlbumTags.Unknown,
                    replayGain = ReplayGain.Unknown,
                ),
                discNumber = tags.disc.tagNumber(),
                trackNumber = tags.track.tagNumber(),
                printedTrackNumber = tags.track,
                discTitle = "",
            )
        }
        return TrackMetadata(
            audioUri = source.uri.toString(),
            title = tags.title.ifBlank { source.name.substringBeforeLast('.').ifBlank { source.uri.toString() } },
            sourceStreamIndex = 0,
            startPositionMillis = 0,
            durationMillis = info.durationMillis,
            fileDetails = AudioFileDetails.Unknown.copy(
                displayName = source.name,
                relativePath = source.folder,
                mimeType = resolver.getType(source.uri).orEmpty(),
                containerFormat = source.name.substringAfterLast('.', "").lowercase(Locale.ROOT),
                scannedAtEpochMillis = System.currentTimeMillis(),
            ),
            audioFormat = AudioFormat.Unknown.copy(
                sampleRateHz = info.sampleRateHz,
                channelCount = info.channels,
                bitRateBps = tags.bitRate.toLongOrNull()?.coerceAtLeast(0) ?: 0,
            ),
            tags = TrackTags.Unknown.copy(
                synchronizedLyrics = source.lyrics?.let { runCatching { readLocalText(context, it) }.getOrNull() }
                    ?: info.tags["syncedlyrics"].orEmpty(),
                lyrics = info.tags["lyrics"].orEmpty().ifBlank { info.tags["unsyncedlyrics"].orEmpty() },
            ),
            replayGain = ReplayGain.Unknown,
            albumPlacement = album,
            artists = listOfNotNull(credit(tags.artist)),
            genres = tags.genre.takeIf { it.isNotBlank() }?.let { listOf(GenreMetadata(it, GenreDetails.Unknown)) }.orEmpty(),
            rawTags = emptyList(),
        )
    }

    private fun credit(name: String): ArtistCredit? = name.takeIf { it.isNotBlank() }?.let {
        ArtistCredit("local:" + it.identity(), it, it, ArtistCreditRole.PRIMARY, "", "", ArtistDetails.Unknown)
    }

    private fun String.identity() = Normalizer.normalize(trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)

    private fun String.tagNumber() = substringBefore('/').toIntOrNull()?.coerceAtLeast(0) ?: 0

    private data class AudioSource(val uri: Uri, val name: String, val folder: String = "", val lyrics: Uri? = null)

    private data class FileTags(
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val albumArtist: String = "",
        val genre: String = "",
        val year: String = "",
        val track: String = "",
        val disc: String = "",
        val bitRate: String = "",
    )

    private companion object {
        val lyricExtensions = listOf("lrc", "ttml")

        val nativeTagNames = setOf(
            "title", "artist", "album", "album_artist", "genre", "date", "track", "disc",
            "lyrics", "unsyncedlyrics", "syncedlyrics",
        )

        val audioExtensions = setOf(
            "aac", "aif", "aiff", "alac", "ape", "caf", "dff", "dsf", "flac", "m4a",
            "mka", "mp3", "mp4", "oga", "ogg", "opus", "tta", "wav", "wv",
        )
    }
}

internal const val MAX_LOCAL_TEXT_BYTES = 1_048_576

internal fun readLocalText(context: Context, uri: Uri): String? =
    context.contentResolver.openInputStream(uri)?.use { stream ->
        val bytes = stream.readNBytes(MAX_LOCAL_TEXT_BYTES + 1)
        require(bytes.size <= MAX_LOCAL_TEXT_BYTES)
        when {
            bytes.size >= 2 && ((bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte()) ||
                (bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte())) -> bytes.toString(Charsets.UTF_16)
            else -> bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }

internal data class ImportResult(val imported: Int = 0, val failed: Int = 0)
