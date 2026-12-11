package com.moriafly.universeplayer.data.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

internal data class PlaylistDocument(
    val uri: Uri,
    val documentId: String,
    val parentId: String,
    val displayName: String,
    val relativePath: String,
)

internal class PlaylistSyncFolder(context: Context, private val tree: Uri) {
    private val resolver = context.contentResolver
    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private val journalDir = File(context.noBackupFilesDir, "playlist_sync_writes")

    fun documents(): List<PlaylistDocument> = buildList {
        val directories = ArrayDeque<Pair<String, String>>()
        val seen = mutableSetOf<String>()
        directories.add(rootId to "")
        while (directories.isNotEmpty()) {
            val (parent, path) = directories.removeFirst()
            if (!seen.add(parent)) {
                continue
            }
            for (child in children(parent)) {
                val relative = if (path.isEmpty()) child.name else "$path/${child.name}"
                if (child.mimeType == Document.MIME_TYPE_DIR) {
                    directories.add(child.id to relative)
                } else if (child.name.substringAfterLast('.').equals("m3u", true) ||
                    child.name.substringAfterLast('.').equals("m3u8", true)
                ) {
                    add(PlaylistDocument(documentUri(child.id), child.id, parent, child.name, relative))
                }
            }
        }
    }.sortedBy(PlaylistDocument::relativePath)

    fun read(uri: Uri): ByteArray = (resolver.openInputStream(uri) ?: throw IOException("Cannot read $uri"))
        .use { it.readBytes() }

    suspend fun create(filename: String, render: suspend (Uri) -> ByteArray): Pair<PlaylistDocument, String> {
        val id = createDocument(rootId, uniqueName(filename), "application/vnd.apple.mpegurl")
        try {
            val bytes = render(id)
            write(id, bytes)
            val revision = bytes.playlistFileRevision()
            checkRevision(id, revision)
            val actual = checkNotNull(describe(id))
            val document = PlaylistDocument(id, actual.id, rootId, actual.name, actual.name)
            return document to revision
        } catch (error: Exception) {
            removeTemporary(id)
            throw error
        }
    }

    fun replace(document: PlaylistDocument, previousRevision: String, bytes: ByteArray): PlaylistDocument {
        val targetRevision = bytes.playlistFileRevision()
        if (targetRevision == previousRevision) {
            checkRevision(document.uri, previousRevision)
            return document
        }
        val transaction = UUID.randomUUID().toString()
        val staged = createDocument(document.parentId, ".universeplayer-$transaction.pending", "application/octet-stream")
        val backupName = ".universeplayer-$transaction.previous"
        var journal: AtomicFile? = null
        try {
            write(staged, bytes)
            checkRevision(staged, targetRevision)
            checkRevision(document.uri, previousRevision)
            val entry = JournalEntry(
                folder = tree.toString(),
                parentId = document.parentId,
                original = document.displayName,
                staged = checkNotNull(describe(staged)).name,
                backup = backupName,
                previousRevision = previousRevision,
                targetRevision = targetRevision,
            )
            journal = saveJournal(transaction, entry)
            val backup = rename(document.uri, backupName)
            checkRevision(backup, previousRevision)
            val target = rename(staged, document.displayName)
            checkRevision(target, targetRevision)
            val actual = checkNotNull(describe(target))
            if (read(backup).playlistFileRevision() == previousRevision && removeTemporary(backup)) {
                journal.delete()
            }
            return document.copy(uri = target, documentId = actual.id, displayName = actual.name)
        } catch (error: Exception) {
            if (journal != null) {
                runCatching { recover(journal, JournalEntry.read(journal)) }
            } else {
                removeTemporary(staged)
            }
            throw error
        }
    }

    fun recoverInterruptedWrites(): Int = journalDir.listFiles().orEmpty().count { file ->
        if (!file.name.endsWith(".json")) {
            return@count false
        }
        val journal = AtomicFile(file)
        runCatching {
            val entry = JournalEntry.read(journal)
            entry.folder == tree.toString() && !recover(journal, entry)
        }.getOrDefault(true)
    }

    private fun recover(journal: AtomicFile, entry: JournalEntry): Boolean {
        val files = children(entry.parentId).associateBy(Child::name)
        val original = files[entry.original]?.let { documentUri(it.id) }
        val backup = files[entry.backup]?.let { documentUri(it.id) }
        val staged = files[entry.staged]?.let { documentUri(it.id) }
        val originalRevision = original?.let { read(it).playlistFileRevision() }
        val backupRevision = backup?.let { read(it).playlistFileRevision() }
        when {
            originalRevision == entry.targetRevision -> {
                if (backup != null && (backupRevision != entry.previousRevision || !removeTemporary(backup))) {
                    return false
                }
            }
            originalRevision == entry.previousRevision && backup == null -> Unit
            original == null && backup != null -> rename(backup, entry.original)
            else -> return false
        }
        if (staged != null && (read(staged).playlistFileRevision() != entry.targetRevision || !removeTemporary(staged))) {
            return false
        }
        journal.delete()
        return true
    }

    private fun saveJournal(transaction: String, entry: JournalEntry): AtomicFile {
        check(journalDir.mkdirs() || journalDir.isDirectory)
        val file = AtomicFile(File(journalDir, "$transaction.json"))
        val stream = file.startWrite()
        try {
            stream.write(entry.json().toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
            return file
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun checkRevision(uri: Uri, revision: String) {
        if (read(uri).playlistFileRevision() != revision) {
            throw IOException("Playlist changed during sync")
        }
    }

    private fun rename(uri: Uri, name: String): Uri {
        val renamed = DocumentsContract.renameDocument(resolver, uri, name) ?: throw IOException("Cannot rename $uri")
        if (describe(renamed)?.name != name) {
            throw IOException("Playlist renamed to a different name")
        }
        return renamed
    }

    private fun write(uri: Uri, bytes: ByteArray) {
        (resolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write $uri")).use { it.write(bytes) }
    }

    private fun createDocument(parentId: String, name: String, mime: String): Uri =
        DocumentsContract.createDocument(resolver, documentUri(parentId), mime, name)
            ?: throw IOException("Cannot create playlist")

    private fun removeTemporary(uri: Uri): Boolean = runCatching {
        DocumentsContract.deleteDocument(resolver, uri)
    }.getOrDefault(false)

    private fun uniqueName(filename: String): String {
        val existing = children(rootId).map { it.name }.toSet()
        if (filename !in existing) {
            return filename
        }
        val stem = filename.substringBeforeLast('.')
        return generateSequence(2) { it + 1 }.map { "$stem ($it).m3u8" }.first { it !in existing }
    }

    private fun documentUri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun children(parentId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        return (resolver.query(uri, columns, null, null, null) ?: throw IOException("Cannot open sync folder")).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Child(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
                }
            }
        }
    }

    private fun describe(uri: Uri): Child? = resolver.query(uri, columns, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) Child(cursor.getString(0), cursor.getString(1), cursor.getString(2)) else null
    }

    private data class Child(val id: String, val name: String, val mimeType: String)

    private data class JournalEntry(
        val folder: String,
        val parentId: String,
        val original: String,
        val staged: String,
        val backup: String,
        val previousRevision: String,
        val targetRevision: String,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("folder", folder).put("parent", parentId).put("original", original).put("staged", staged)
            .put("backup", backup).put("previous_revision", previousRevision).put("target_revision", targetRevision)

        companion object {
            fun read(file: AtomicFile): JournalEntry {
                val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
                return JournalEntry(
                    folder = json.getString("folder"),
                    parentId = json.getString("parent"),
                    original = json.getString("original"),
                    staged = json.getString("staged"),
                    backup = json.getString("backup"),
                    previousRevision = json.getString("previous_revision"),
                    targetRevision = json.getString("target_revision"),
                )
            }
        }
    }

    companion object {
        private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    }
}
