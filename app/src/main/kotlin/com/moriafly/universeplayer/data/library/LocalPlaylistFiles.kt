package com.moriafly.universeplayer.data.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.net.toUri
import com.moriafly.universeplayer.data.entity.Playlist
import java.io.InputStreamReader
import java.math.BigDecimal
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.ByteBuffer
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal class LocalPlaylistFiles(
    private val context: Context,
    private val library: MusicLibraryRepository,
    private val importer: LocalMusicImport,
) {
    private val resolver = context.contentResolver

    suspend fun importPlaylist(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val parsed = resolvePlaylist(uri)
        if (parsed.trackIds.isNotEmpty() || parsed.missing == 0) {
            library.createPlaylist(Playlist(UUID.randomUUID(), parsed.name), parsed.trackIds)
        }
        ImportResult(parsed.trackIds.size, parsed.missing)
    }

    suspend fun resolvePlaylist(
        uri: Uri,
        bytes: ByteArray? = null,
        name: String? = null,
    ): ResolvedPlaylist = withContext(Dispatchers.IO) {
        val filename = name ?: displayName(uri)
        val playlistFile = try {
            read(uri, bytes)
        } catch (error: CharacterCodingException) {
            if (!filename.endsWith(".m3u", ignoreCase = true)) {
                throw error
            }
            read(uri, bytes, Charset.forName("windows-1252"))
        }
        val paths = SharedPlaylistPaths(context)
        val base = paths.forUri(uri)?.parent()
        val indexed = library.observeSongs().first().sortedBy(Song::startPositionMillis)
        val byUri = indexed.groupBy { it.uri.toUri().normalizeScheme() }
        val byDocument = indexed.mapNotNull { song ->
            paths.documentKey(song.uri.toUri())?.let { it to song }
        }.groupBy({ it.first }, { it.second })
        val byPath = indexed.mapNotNull { song ->
            paths.forUri(song.uri.toUri())?.let { it to song }
        }.groupBy({ it.first }, { it.second })
        val imported = mutableMapOf<StoragePath, UUID>()

        val tracks = linkedSetOf<UUID>()
        var missing = 0
        for (entry in playlistFile.entries) {
            ensureActive()
            val trackUri = entry.location.toUri().normalizeScheme()
            val path = paths.forUri(trackUri) ?: paths.resolve(entry.location, base)
            val candidates = byUri[trackUri] ?: paths.documentKey(trackUri)?.let(byDocument::get) ?: path?.let(byPath::get)
            val found = if (entry.hasRange) {
                candidates?.firstOrNull(entry::matches)?.id
            } else {
                candidates?.firstOrNull()?.id ?: path?.let { location ->
                    imported[location] ?: paths.readableAudio(location)?.let { audio ->
                        importer.playlistEntry(
                            audio,
                            location.path.fileName.toString(),
                            location.path.parent?.toString().orEmpty(),
                        )?.also { imported[location] = it }
                    }
                }
            }
            if (found == null) {
                missing++
            } else {
                tracks.add(found)
            }
        }
        val title = playlistFile.title ?: filename.substringBeforeLast('.').ifBlank { filename }
        ResolvedPlaylist(title, tracks.toList(), missing)
    }

    suspend fun exportPlaylist(playlist: Playlist, target: Uri): Int = withContext(Dispatchers.IO) {
        val rendered = renderPlaylist(library.playlistContentsForExport(playlist.id), target)
        checkNotNull(resolver.openOutputStream(target, "wt")).use { it.write(rendered.bytes) }
        rendered.count
    }

    suspend fun renderPlaylist(contents: PlaylistContents, target: Uri): RenderedPlaylist = withContext(Dispatchers.IO) {
        val songs = library.observeSongs().first().associateBy(Song::id)
        val paths = SharedPlaylistPaths(context)
        val base = paths.forUri(target)?.parent()
        var count = 0
        val text = buildString {
            appendLine("#EXTM3U")
            appendLine("#PLAYLIST:${contents.playlist.name.m3uLabel()}")
            for (id in contents.trackIds) {
                ensureActive()
                val song = songs[id] ?: songs[library.resolveTrackId(id)] ?: continue
                val location = paths.exportLocation(song.uri.toUri(), base)
                val seconds = if (song.durationMillis > 0) song.durationMillis / 1_000 else -1
                val label = listOf(song.artist, song.title).filter(String::isNotBlank).joinToString(" - ").m3uLabel()
                appendLine("#EXTINF:$seconds,$label")
                if ((song.isCueTrack || song.startPositionMillis > 0L) && song.durationMillis > 0L) {
                    val start = song.startPositionMillis
                    val end = start + song.durationMillis
                    appendLine("#EXTVLCOPT:start-time=${BigDecimal.valueOf(start, 3).toPlainString()}")
                    appendLine("#EXTVLCOPT:stop-time=${BigDecimal.valueOf(end, 3).toPlainString()}")
                }
                appendLine(location)
                count++
            }
        }
        RenderedPlaylist(text.toByteArray(Charsets.UTF_8), count)
    }

    private fun displayName(uri: Uri): String = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?.takeIf(String::isNotBlank) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Playlist.m3u8"

    private fun read(uri: Uri, bytes: ByteArray?, fallback: Charset? = null): M3u {
        val stream = (bytes?.inputStream() ?: checkNotNull(resolver.openInputStream(uri))).buffered()
        return stream.use {
            stream.mark(2)
            val first = stream.read()
            val second = stream.read()
            stream.reset()
            val charset = when {
                first == 0xFE && second == 0xFF || first == 0xFF && second == 0xFE -> Charsets.UTF_16
                else -> fallback ?: Charsets.UTF_8
            }
            InputStreamReader(stream, charset.newDecoder()).buffered().useLines { lines -> M3u.parse(lines) }
        }
    }

    private fun String.m3uLabel() = replace('\r', ' ').replace('\n', ' ')
}

internal data class PlaylistContents(val playlist: Playlist, val trackIds: List<UUID>) {
    val revision: String get() {
        val digest = MessageDigest.getInstance("SHA-256")
        val name = playlist.name.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(name.size).array())
        digest.update(name)
        trackIds.forEach { digest.update(it.toString().toByteArray(Charsets.US_ASCII)) }
        return Base64.encodeToString(digest.digest(), Base64.NO_WRAP)
    }
}

internal data class ResolvedPlaylist(val name: String, val trackIds: List<UUID>, val missing: Int)

internal data class RenderedPlaylist(val bytes: ByteArray, val count: Int)

internal fun ByteArray.playlistFileRevision(): String =
    Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(this), Base64.NO_WRAP)

internal fun playlistFilename(name: String, fallback: String): String =
    name.replace(Regex("[\\\\/\\p{Cntrl}]"), "_").trim().ifBlank { fallback } + ".m3u8"

internal data class M3uEntry(val location: String, val startMillis: Long? = null, val stopMillis: Long? = null) {
    val hasRange: Boolean get() = startMillis != null || stopMillis != null

    fun matches(song: Song): Boolean {
        val start = startMillis ?: 0L
        if (song.startPositionMillis != start) return false
        return stopMillis == null || (song.durationMillis > 0 && song.startPositionMillis + song.durationMillis == stopMillis)
    }
}

internal data class M3u(val title: String?, val entries: List<M3uEntry>) {
    companion object {
        fun parse(lines: Sequence<String>): M3u {
            var title: String? = null
            var startMillis: Long? = null
            var stopMillis: Long? = null
            val entries = buildList {
                for (raw in lines) {
                    val line = raw.removePrefix("\uFEFF").trim()
                    when {
                        line.isEmpty() -> Unit
                        line.startsWith("#EXT-X-", ignoreCase = true) -> error("Expected a local music playlist")
                        line.startsWith("#PLAYLIST:", ignoreCase = true) -> {
                            title = line.substringAfter(':').trim().takeIf(String::isNotEmpty)
                        }
                        line.startsWith("#EXTVLCOPT:start-time=", ignoreCase = true) -> startMillis = line.m3uMillis()
                        line.startsWith("#EXTVLCOPT:stop-time=", ignoreCase = true) -> stopMillis = line.m3uMillis()
                        line.startsWith('#') -> Unit
                        else -> {
                            add(M3uEntry(line, startMillis, stopMillis))
                            startMillis = null
                            stopMillis = null
                        }
                    }
                }
            }
            return M3u(title, entries)
        }

        private fun String.m3uMillis(): Long? = substringAfter('=').trim().toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0.0 && it <= Long.MAX_VALUE / 1_000.0 }
            ?.let { (it * 1_000).roundToLong() }
    }
}

internal class SharedPlaylistPaths(private val context: Context) {
    private val resolver = context.contentResolver
    private val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
    private val primary = MediaStore.VOLUME_EXTERNAL_PRIMARY
    private val volumeRoots = buildMap {
        for (volume in volumes) {
            val name = if (volume.isPrimary) primary else volume.uuid?.lowercase(Locale.ROOT)
            val root = volume.directory?.toPath()?.normalize()
            if (name != null && root != null) {
                put(name, root)
            }
        }
        putIfAbsent(primary, Environment.getExternalStorageDirectory().toPath().normalize())
    }
    private val roots = volumeRoots.entries.map { it.value to it.key } +
        listOf(Paths.get("/sdcard") to primary, Paths.get("/storage/self/primary") to primary, Paths.get("/mnt/sdcard") to primary)
    private val audio = LocalAudioIdentity(context)
    private val records by lazy(::readMediaStore)
    private val byMediaKey by lazy { records.groupBy(MediaEntry::id) }
    private val byPath by lazy { records.groupBy(MediaEntry::path) }
    private val trees by lazy {
        resolver.persistedUriPermissions.mapNotNull { permission ->
            val uri = permission.uri
            if (!permission.isReadPermission || uri.authority != EXTERNAL_DOCUMENTS || !DocumentsContract.isTreeUri(uri)) {
                null
            } else {
                storageDocumentPath(DocumentsContract.getTreeDocumentId(uri))?.let { uri to it }
            }
        }
    }

    fun documentKey(uri: Uri): Pair<String, String>? {
        if (!DocumentsContract.isDocumentUri(context, uri)) {
            return null
        }
        val authority = uri.authority ?: return null
        return authority to DocumentsContract.getDocumentId(uri)
    }

    fun forUri(uri: Uri): StoragePath? = when (uri.scheme) {
        "file" -> uri.path?.let(::absolute)
        "content" -> when (uri.authority) {
            EXTERNAL_DOCUMENTS -> documentKey(uri)?.second?.let(::storageDocumentPath)
            DOWNLOADS_DOCUMENTS -> documentKey(uri)?.second?.takeIf { it.startsWith("raw:") }
                ?.removePrefix("raw:")?.let(::absolute)
            MediaStore.AUTHORITY -> forMediaUri(uri)
            else -> null
        }
        else -> null
    }

    fun resolve(location: String, base: StoragePath?): StoragePath? {
        if (location.indexOf('\u0000') >= 0) {
            return null
        }
        if (location.startsWith("file:", ignoreCase = true)) {
            val uri = location.toUri()
            return uri.path?.takeIf { uri.authority.isNullOrEmpty() || uri.authority.equals("localhost", true) }
                ?.let(::absolute)
        }
        val windowsDrive = location.length >= 3 && location[0].isLetter() && location[1] == ':' && location[2] in "/\\"
        if (windowsDrive || location.contains("://") || location.startsWith("\\\\") || location.startsWith("//")) {
            return null
        }
        val path = Paths.get(location.replace('\\', '/'))
        if (path.isAbsolute) {
            return absolute(path.toString())
        }
        return base?.path?.resolve(path)?.let { StoragePath.normalized(base.volume, it) }
    }

    fun readableAudio(location: StoragePath): Uri? {
        val document = trees.firstNotNullOfOrNull { (tree, root) ->
            if (root.volume == location.volume && (root.path.toString().isEmpty() || location.path.startsWith(root.path))) {
                val volumeId = DocumentsContract.getTreeDocumentId(tree).substringBefore(':')
                val documentId = "$volumeId:${location.path}"
                DocumentsContract.buildDocumentUriUsingTree(tree, documentId).takeIf(audio::canRead)
            } else {
                null
            }
        }
        return document ?: byPath[location]?.singleOrNull()?.uri?.takeIf(audio::canRead)
    }

    fun exportLocation(uri: Uri, base: StoragePath?): String {
        val location = forUri(uri) ?: return uri.toString()
        val filename = if (base != null && location.volume == base.volume) {
            base.path.relativize(location.path).toString()
        } else {
            volumeRoots[location.volume]?.resolve(location.path)?.toString() ?: return uri.toString()
        }
        if (filename.any { it == '\r' || it == '\n' || it == '\\' } || filename != filename.trim()) {
            return volumeRoots[location.volume]?.resolve(location.path)?.toFile()?.let(Uri::fromFile)?.toString() ?: uri.toString()
        }
        return if (filename.startsWith('#')) "./$filename" else filename
    }

    private fun storageDocumentPath(documentId: String): StoragePath? {
        val colon = documentId.indexOf(':')
        if (colon <= 0) {
            return null
        }
        val name = documentId.substring(0, colon).lowercase(Locale.ROOT)
        val volume = if (name == "primary") primary else name
        return StoragePath.normalized(volume, Paths.get(documentId.substring(colon + 1)))
    }

    private fun absolute(filename: String): StoragePath? {
        if (filename.indexOf('\u0000') >= 0) {
            return null
        }
        val path = Paths.get(filename).normalize()
        return roots.firstNotNullOfOrNull { (root, volume) ->
            if (path.isAbsolute && path.startsWith(root)) StoragePath.normalized(volume, root.relativize(path)) else null
        }
    }

    private fun forMediaUri(uri: Uri): StoragePath? {
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        val volume = runCatching { MediaStore.getVolumeName(uri) }.getOrNull() ?: return null
        val matches = byMediaKey[id].orEmpty()
        return if (volume == MediaStore.VOLUME_EXTERNAL) {
            matches.singleOrNull()?.path
        } else {
            matches.firstOrNull { it.path.volume == volume }?.path
        }
    }

    private fun readMediaStore(): List<MediaEntry> = try {
        resolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.MediaColumns.VOLUME_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val volume = cursor.getString(1) ?: continue
                    val name = cursor.getString(3) ?: continue
                    val relative = Paths.get(cursor.getString(2).orEmpty()).resolve(name)
                    val path = StoragePath.normalized(volume, relative) ?: continue
                    val id = cursor.getLong(0)
                    add(MediaEntry(id, ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(volume), id), path))
                }
            }
        }.orEmpty()
    } catch (_: SecurityException) {
        emptyList()
    }

    private data class MediaEntry(val id: Long, val uri: Uri, val path: StoragePath)

    companion object {
        private const val EXTERNAL_DOCUMENTS = "com.android.externalstorage.documents"
        private const val DOWNLOADS_DOCUMENTS = "com.android.providers.downloads.documents"
    }
}

internal data class StoragePath(val volume: String, val path: Path) {
    fun parent(): StoragePath = copy(path = path.parent ?: Paths.get(""))

    companion object {
        fun normalized(volume: String, path: Path): StoragePath? {
            val normalized = path.normalize()
            return if (!normalized.isAbsolute && !normalized.startsWith("..")) StoragePath(volume, normalized) else null
        }
    }
}
