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
import com.moriafly.universeplayer.data.entity.AlbumRipLog
import com.moriafly.universeplayer.data.metadata.AlbumTags
import com.moriafly.universeplayer.data.metadata.ArtistCreditRole
import com.moriafly.universeplayer.data.metadata.ArtistDetails
import com.moriafly.universeplayer.data.metadata.AudioFileDetails
import com.moriafly.universeplayer.data.metadata.AudioFormat
import com.moriafly.universeplayer.data.metadata.GenreDetails
import com.moriafly.universeplayer.data.metadata.ReplayGain
import com.moriafly.universeplayer.data.metadata.TrackTags
import com.moriafly.universeplayer.playback.inspectAudioFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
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
        val sources = mutableListOf<AudioSource>()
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
            for ((document, name, type) in documents) {
                if (type == DocumentsContract.Document.MIME_TYPE_DIR) {
                    pending.add(document to listOf(folder, name).filter { it.isNotBlank() }.joinToString("/"))
                } else if (type.startsWith("audio/") || name.substringAfterLast('.').lowercase(Locale.ROOT) in audioExtensions
                    || name.endsWith(".cue", ignoreCase = true) || name.endsWith(".log", ignoreCase = true)
                ) {
                    sources.add(AudioSource(
                        DocumentsContract.buildDocumentUriUsingTree(tree, document),
                        name,
                        folder,
                        lyrics[name.substringBeforeLast('.').lowercase(Locale.ROOT)],
                    ))
                }
            }
        }
        import(sources)
    }

    suspend fun refreshEditedTrack(id: UUID) = withContext(Dispatchers.IO) {
        val track = checkNotNull(library.getTrack(id))
        val file = checkNotNull(library.getAudioFile(track.audioFileId))
        val metadata = probe(AudioSource(file.uri.toUri(), file.displayName, file.relativePath)).metadata
        if (library.isCueTrack(id)) {
            library.indexTrack(metadata)
            return@withContext
        }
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
            index(AudioSource(uri, name, folder)).firstOrNull()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun import(sources: List<AudioSource>): ImportResult {
        val (logs, music) = sources.partition { it.name.endsWith(".log", ignoreCase = true) }
        val (descriptors, audio) = music.partition { it.name.endsWith(".cue", ignoreCase = true) }
        val (cueFiles, unmatched) = resolveCueFiles(descriptors, audio)
        val foldersWithLogs = logs.mapTo(hashSetOf(), AudioSource::folder)
        val indexedByFolder = mutableMapOf<String, MutableSet<UUID>>()
        var imported = 0
        var failed = unmatched
        val reconnect = library.hasFilesToReconnect()
        for (source in audio) {
            currentCoroutineContext().ensureActive()
            try {
                val indexed = index(source, reconnect, cueFiles[source.uri])
                imported += indexed.size
                if (foldersWithLogs.isNotEmpty()) {
                    var folder = source.folder
                    while (true) {
                        if (folder in foldersWithLogs) indexedByFolder.getOrPut(folder) { mutableSetOf() }.addAll(indexed)
                        if (folder.isEmpty()) break
                        folder = folder.substringBeforeLast('/', "")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A malformed or inaccessible file should not interrupt the rest of the scan.
                failed++
            }
        }
        for (source in logs) {
            currentCoroutineContext().ensureActive()
            val candidates = indexedByFolder[source.folder] ?: continue
            try {
                val text = readRipLogText(context, source.uri) ?: continue
                val log = RipLog.parse(text) ?: continue
                val album = library.matchRipLogAlbum(log, candidates) ?: continue
                library.attachRipLog(AlbumRipLog(album, source.uri.toString(), source.name, text))
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                // Continue scanning the album when a sidecar is unreadable.
            } catch (_: IllegalArgumentException) {
                // Ignore malformed or oversized auxiliary logs.
            } catch (_: SecurityException) {
                // The provider can revoke access while the scan runs.
            }
        }
        return ImportResult(imported, failed)
    }

    private suspend fun index(source: AudioSource, reconnect: Boolean = false, sidecar: CueFile? = null): List<UUID> {
        val (metadata, embeddedCue) = probe(source)
        val segments = sidecar?.let { cueTracks(metadata, it) }.orEmpty().ifEmpty {
            val embedded = embeddedCue?.let(CueSheet::parse)
            if (embedded == null) {
                emptyList()
            } else {
                val part = embedded.files.singleOrNull {
                    it.path.replace('\\', '/').substringAfterLast('/').equals(source.name, ignoreCase = true)
                } ?: embedded.files.singleOrNull()
                part?.let { cueTracks(metadata, CueFile(embedded, it, source.name.substringBeforeLast('.'))) }.orEmpty()
            }
        }.ifEmpty {
            if (!source.name.endsWith(".flac", ignoreCase = true)) {
                emptyList()
            } else {
                val sheet = try {
                    resolver.openInputStream(source.uri)?.use(FlacCueSheet::read)
                } catch (_: IOException) {
                    null
                }
                if (sheet == null) emptyList()
                else cueTracks(metadata, CueFile(sheet, sheet.files.single(), source.name.substringBeforeLast('.')))
            }
        }
        val aliases = fileIdentity.aliasesFor(source.uri)
        val known = library.getFilesForAliases(aliases)
        if (reconnect && known.isEmpty()) {
            val signature = fileIdentity.reconnectSignature(source.uri)
            if (signature != null) {
                val matches = library.getFilesToReconnect(signature)
                val siblings = matches.filter { it.relativePath == metadata.fileDetails.relativePath }
                val file = siblings.singleOrNull { it.displayName == metadata.fileDetails.displayName }
                    ?: siblings.singleOrNull()
                    ?: matches.singleOrNull { it.displayName == metadata.fileDetails.displayName }
                    ?: matches.singleOrNull()
                if (file != null) {
                    val reconnected = library.reconnectAudioFile(file.id, metadata, aliases)
                    if (reconnected != null && segments.isEmpty()) return listOf(reconnected)
                }
            }
        }
        val preferred = known.firstOrNull { it.uri == metadata.audioUri || fileIdentity.canRead(it.uri.toUri()) }
        if (segments.isNotEmpty()) {
            return library.indexCueTracks(segments, aliases, preferred?.uri ?: metadata.audioUri)
        }
        return listOf(library.indexTrack(
            metadata = metadata,
            aliases = aliases,
            preferredUri = preferred?.uri ?: metadata.audioUri,
            keepSyncedLyrics = source.lyrics == null,
        ))
    }

    private suspend fun resolveCueFiles(
        descriptors: List<AudioSource>,
        audio: List<AudioSource>,
    ): Pair<Map<Uri, CueFile>, Int> {
        if (descriptors.isEmpty()) return emptyMap<Uri, CueFile>() to 0
        val byPath = audio.groupBy { it.path.identity() }
        val byStem = audio.groupBy { it.path.substringBeforeLast('.').identity() }
        val bindings = mutableMapOf<Uri, CueFile>()
        var unmatched = 0
        for (descriptor in descriptors.sortedBy { it.path.identity() }) {
            currentCoroutineContext().ensureActive()
            val sheet = try {
                readLocalText(context, descriptor.uri)?.let(CueSheet::parse)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (sheet == null) {
                unmatched++
                continue
            }
            var missing = false
            for (part in sheet.files) {
                val path = cueTargetPath(descriptor.folder, part.path.ifBlank { descriptor.name.substringBeforeLast('.') })
                val match = path?.let {
                    byPath[it.identity()]?.singleOrNull() ?: byStem[it.substringBeforeLast('.').identity()]?.singleOrNull()
                }
                if (match == null) {
                    missing = true
                    continue
                }
                val name = descriptor.name.substringBeforeLast('.')
                val current = bindings[match.uri]
                if (current == null || (name.equals(match.name.substringBeforeLast('.'), ignoreCase = true) &&
                        !current.name.equals(name, ignoreCase = true))
                ) {
                    bindings[match.uri] = CueFile(sheet, part, name)
                }
            }
            if (missing) unmatched++
        }
        return bindings to unmatched
    }

    private fun cueTargetPath(folder: String, filename: String): String? {
        val normalized = filename.replace('\\', '/')
        // Absolute rip paths can still identify a same-named file in the selected folder.
        val path = if (normalized.startsWith('/') || ':' in normalized) normalized.substringAfterLast('/') else normalized
        val parts = folder.split('/').filter(String::isNotBlank).toMutableList()
        for (piece in path.split('/')) {
            when (piece) {
                "", "." -> Unit
                ".." -> if (parts.size <= 1) return null else parts.removeAt(parts.lastIndex)
                else -> parts.add(piece)
            }
        }
        return parts.joinToString("/")
    }

    private fun cueTracks(base: TrackMetadata, cue: CueFile): List<CueTrackImport> {
        val (sheet, file, name) = cue
        val fileEnd = file.endMillis?.coerceAtMost(base.durationMillis) ?: base.durationMillis
        if (file.tracks.last().startMillis >= fileEnd) return emptyList()
        val original = base.albumPlacement
        val albumTitle = sheet.title.ifBlank { original?.album?.title ?: name }
        val albumArtists = listOfNotNull(credit(sheet.performer)).ifEmpty {
            original?.album?.artists.orEmpty().ifEmpty { base.artists }
        }
        val year = sheet.year ?: original?.album?.releaseYear ?: 0
        val album = AlbumMetadata(
            identityKey = listOf(albumTitle, albumArtists.firstOrNull()?.name.orEmpty(), year.toString())
                .joinToString("\u0000") { it.identity() },
            title = albumTitle,
            releaseYear = year,
            artists = albumArtists,
            tags = original?.album?.tags ?: AlbumTags.Unknown,
            replayGain = original?.album?.replayGain ?: ReplayGain.Unknown,
        )
        return file.tracks.mapIndexedNotNull { index, track ->
            if (!track.audio) return@mapIndexedNotNull null
            val end = file.tracks.getOrNull(index + 1)?.startMillis ?: fileEnd
            val tags = if (file.tracks.size == 1) base.tags else base.tags.copy(lyrics = "", synchronizedLyrics = "")
            val title = track.title.ifBlank { if (file.tracks.size == 1) base.title else "${base.title} ${track.number}" }
            CueTrackImport(track.number, base.copy(
                title = title,
                startPositionMillis = track.startMillis,
                durationMillis = end - track.startMillis,
                tags = tags,
                albumPlacement = TrackAlbumPlacement(
                    album = album,
                    discNumber = original?.discNumber ?: 0,
                    trackNumber = track.number,
                    printedTrackNumber = track.number.toString(),
                    discTitle = original?.discTitle.orEmpty(),
                ),
                artists = listOfNotNull(credit(track.performer.ifBlank { sheet.performer })).ifEmpty { base.artists },
                genres = if (sheet.genre.isBlank()) base.genres else listOf(GenreMetadata(sheet.genre, GenreDetails.Unknown)),
            ))
        }
    }

    private suspend fun probe(source: AudioSource): ProbedAudio {
        fun MediaMetadataRetriever.tag(key: Int) = extractMetadata(key)?.trim().orEmpty()

        val info = inspectAudioFile(resolver, source.uri, nativeTagNames)
        val fileStamp = resolver.audioFileStamp(source.uri)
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
        val metadata = TrackMetadata(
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
                sizeBytes = fileStamp.sizeBytes,
                modifiedAtEpochMillis = fileStamp.modifiedAtMillis,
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
        return ProbedAudio(metadata, info.tags["cuesheet"])
    }

    private fun credit(name: String): ArtistCredit? = name.takeIf { it.isNotBlank() }?.let {
        ArtistCredit("local:" + it.identity(), it, it, ArtistCreditRole.PRIMARY, "", "", ArtistDetails.Unknown)
    }

    private fun String.identity() = Normalizer.normalize(trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)

    private fun String.tagNumber() = substringBefore('/').toIntOrNull()?.coerceAtLeast(0) ?: 0

    private data class AudioSource(val uri: Uri, val name: String, val folder: String = "", val lyrics: Uri? = null) {
        val path = if (folder.isEmpty()) name else "$folder/$name"
    }

    private data class CueFile(val sheet: CueSheet, val file: CueSheet.AudioFile, val name: String)

    private data class ProbedAudio(val metadata: TrackMetadata, val embeddedCue: String?)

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
            "lyrics", "unsyncedlyrics", "syncedlyrics", "cuesheet",
        )

        val audioExtensions = setOf(
            "aac", "aif", "aiff", "alac", "ape", "caf", "dff", "dsf", "flac", "m4a",
            "mka", "mp3", "mp4", "oga", "ogg", "opus", "tta", "wav", "wv",
        )
    }
}

internal const val MAX_LOCAL_TEXT_BYTES = 1_048_576

internal fun readRipLogText(context: Context, uri: Uri): String? =
    readLocalText(context, uri, Charset.forName("windows-1252"))

internal fun readLocalBytes(
    context: Context,
    uri: Uri,
    maxBytes: Int = MAX_LOCAL_TEXT_BYTES,
): ByteArray? =
    context.contentResolver.openInputStream(uri)?.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(count <= maxBytes - output.size())
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }

internal fun readLocalText(context: Context, uri: Uri, fallbackCharset: Charset? = null): String? =
    readLocalBytes(context, uri)?.let { bytes ->
        when {
            bytes.size >= 2 && ((bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte()) ||
                (bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte())) -> bytes.toString(Charsets.UTF_16)
            fallbackCharset != null -> {
                try {
                    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
                } catch (_: CharacterCodingException) {
                    bytes.toString(fallbackCharset)
                }
            }
            else -> bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }

internal data class ImportResult(val imported: Int = 0, val failed: Int = 0)
