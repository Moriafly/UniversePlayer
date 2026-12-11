package com.moriafly.universeplayer.data.library

import android.content.Context
import android.net.Uri
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistSyncLink
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PlaylistSyncIssue(val path: String, val reason: Reason, val count: Int = 0) {
    enum class Reason { UNMATCHED_TRACKS, MISSING_FILE, UNAVAILABLE, CHANGED_DURING_SYNC, RECOVERY_PENDING }
}

internal data class PlaylistSyncReport(
    val imported: Int,
    val exported: Int,
    val conflicts: Int,
    val issues: List<PlaylistSyncIssue>,
)

internal class PlaylistFolderSync(
    private val context: Context,
    private val library: MusicLibraryRepository,
    private val playlistFiles: LocalPlaylistFiles,
) {
    suspend fun sync(tree: Uri, conflictSuffix: (String) -> String, defaultName: String): PlaylistSyncReport =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                Run(tree, conflictSuffix, defaultName).run()
            }
        }

    private inner class Run(tree: Uri, private val conflictName: (String) -> String, private val defaultName: String) {
        private val folder = PlaylistSyncFolder(context, tree)
        private val folderUri = tree.toString()
        private var imported = 0
        private var exported = 0
        private var conflicts = 0
        private val issues = mutableListOf<PlaylistSyncIssue>()
        private var links = mutableMapOf<String, PlaylistSyncLink>()
        private var local = mutableMapOf<UUID, PlaylistContents>()
        private var paths = emptySet<String>()
        private val seenLinks = mutableSetOf<String>()

        suspend fun run(): PlaylistSyncReport {
            val unfinished = folder.recoverInterruptedWrites()
            if (unfinished > 0) {
                issues.add(PlaylistSyncIssue("", PlaylistSyncIssue.Reason.RECOVERY_PENDING, unfinished))
            }
            val documents = folder.documents()
            paths = documents.mapTo(mutableSetOf(), PlaylistDocument::relativePath)
            local = library.getPlaylistsWithEntries().associateBy { it.playlist.id }.toMutableMap()
            links = library.getPlaylistSyncLinks(folderUri).associateBy(PlaylistSyncLink::relativePath).toMutableMap()
            for (document in documents) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                recordErrors(document.relativePath) { syncDocument(document) }
            }
            for (link in links.values) {
                if (link.relativePath !in seenLinks && link.relativePath !in paths && link.playlistId in local) {
                    issues.add(PlaylistSyncIssue(link.relativePath, PlaylistSyncIssue.Reason.MISSING_FILE))
                }
            }
            val linked = links.values.mapTo(mutableSetOf(), PlaylistSyncLink::playlistId)
            for (playlist in library.getPlaylistsWithEntries()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (playlist.playlist.id !in linked) {
                    recordErrors(playlist.playlist.name) { exportNew(playlist) }
                }
            }
            return PlaylistSyncReport(imported, exported, conflicts, issues.toList())
        }

        private suspend fun syncDocument(document: PlaylistDocument) {
            val bytes = folder.read(document.uri)
            val revision = bytes.playlistFileRevision()
            val previous = findLink(document, revision)
            if (previous != null) {
                seenLinks.add(previous.relativePath)
            }
            val current = previous?.playlistId?.let(local::get)
            val fileChanged = previous?.fileRevision != revision
            val localChanged = current != null && previous.localRevision != current.revision

            if (previous != null && !fileChanged) {
                if (current != null && localChanged) {
                    val rendered = render(current, document.uri)
                    val updated = folder.replace(document, revision, rendered)
                    saveLink(updated.toLink(current, rendered.playlistFileRevision()), previous)
                    if (!rendered.contentEquals(bytes)) {
                        exported++
                    }
                } else if (previous.relativePath != document.relativePath || previous.documentId != document.documentId) {
                    saveLink(previous.copy(relativePath = document.relativePath, documentId = document.documentId), previous)
                }
                return
            }

            if (bytes.isEmpty()) {
                issues.add(PlaylistSyncIssue(document.relativePath, PlaylistSyncIssue.Reason.UNAVAILABLE))
                return
            }
            val incoming = playlistFiles.resolvePlaylist(document.uri, bytes, document.displayName)
            if (incoming.missing > 0) {
                issues.add(PlaylistSyncIssue(document.relativePath, PlaylistSyncIssue.Reason.UNMATCHED_TRACKS, incoming.missing))
                return
            }

            if (current != null && current.sameContents(incoming)) {
                saveLink(document.toLink(current, revision), previous)
                return
            }
            if (previous == null) {
                val linked = links.values.mapTo(mutableSetOf(), PlaylistSyncLink::playlistId)
                val same = local.values.firstOrNull { it.playlist.id !in linked && it.sameContents(incoming) }
                if (same != null) {
                    saveLink(document.toLink(same, revision), null)
                    return
                }
            }

            val conflict = current != null && localChanged
            val playlist = when {
                conflict -> Playlist(UUID.randomUUID(), conflictName(incoming.name))
                current != null -> current.playlist.copy(name = incoming.name)
                else -> Playlist(UUID.randomUUID(), incoming.name)
            }
            val resolved = PlaylistContents(playlist, incoming.trackIds)
            val link = document.toLink(resolved, revision)
            if (folder.read(document.uri).playlistFileRevision() != revision ||
                !library.applyPlaylistFromSync(current, resolved, link, previous)
            ) {
                issues.add(PlaylistSyncIssue(document.relativePath, PlaylistSyncIssue.Reason.CHANGED_DURING_SYNC))
                return
            }
            rememberLink(link, previous)
            local[playlist.id] = resolved
            imported++
            if (conflict) {
                conflicts++
            }
        }

        private suspend fun exportNew(playlist: PlaylistContents) {
            val (document, revision) = folder.create(playlistFilename(playlist.playlist.name, defaultName)) {
                render(playlist, it)
            }
            saveLink(document.toLink(playlist, revision), null)
            exported++
        }

        private suspend fun render(playlist: PlaylistContents, uri: Uri): ByteArray {
            val rendered = playlistFiles.renderPlaylist(playlist, uri)
            if (rendered.count != playlist.trackIds.size) {
                throw IOException("Some playlist tracks disappeared during sync")
            }
            return rendered.bytes
        }

        private fun findLink(document: PlaylistDocument, revision: String): PlaylistSyncLink? {
            val exact = links[document.relativePath]
            if (exact != null) {
                return exact
            }
            val moved = links.values.filter { it.relativePath !in paths && it.relativePath !in seenLinks }
            return moved.firstOrNull { it.documentId == document.documentId }
                ?: moved.singleOrNull { it.fileRevision == revision }
        }

        private fun PlaylistContents.sameContents(parsed: ResolvedPlaylist): Boolean =
            playlist.name == parsed.name && trackIds == parsed.trackIds

        private fun PlaylistDocument.toLink(playlist: PlaylistContents, fileRevision: String) = PlaylistSyncLink(
            folderUri = folderUri,
            relativePath = relativePath,
            documentId = documentId,
            playlistId = playlist.playlist.id,
            localRevision = playlist.revision,
            fileRevision = fileRevision,
        )

        private suspend fun saveLink(link: PlaylistSyncLink, previous: PlaylistSyncLink?) {
            library.savePlaylistSyncLink(link, previous)
            rememberLink(link, previous)
        }

        private fun rememberLink(link: PlaylistSyncLink, previous: PlaylistSyncLink?) {
            if (previous != null) {
                links.remove(previous.relativePath)
            }
            links[link.relativePath] = link
            seenLinks.add(link.relativePath)
        }

        private suspend fun recordErrors(path: String, action: suspend () -> Unit) {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                issues.add(PlaylistSyncIssue(path, PlaylistSyncIssue.Reason.UNAVAILABLE))
            }
        }
    }

    private companion object {
        val mutex = Mutex()
    }
}
