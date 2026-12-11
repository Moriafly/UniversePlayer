package com.moriafly.universeplayer.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.room.RoomDatabase
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.library.LocalAudioIdentity
import com.moriafly.universeplayer.data.library.UnavailableAudioPrefix
import java.io.File
import java.io.FileOutputStream
import java.io.DataInputStream
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class BackupPreview(
    val storage: PlayerStorage,
    val createdAt: Long,
    val songs: Int,
    val playlists: Int,
    val filesToReconnect: Int,
)

internal class LocalLibraryBackup(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val identity = LocalAudioIdentity(context)

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val workspace = newWorkspace()
        try {
            val storage = PlayerStorage.active(context)
            val database = File(workspace, DatabaseFile)
            val createdAt = System.currentTimeMillis()
            PlayerDatabase.getInstance(context).openHelper.writableDatabase.execSQL(
                "VACUUM INTO ?",
                arrayOf(database.absolutePath),
            )
            val manifest = JSONObject()
                .put("format", Format)
                .put("version", Version)
                .put("createdAt", createdAt)
                .put("installation", PlayerStorage.installationId(context))
            File(workspace, ManifestFile).writeText(manifest.toString())
            File(workspace, LibraryPreferencesFile).writeText(
                BackupPreferences.export(storage.preferences("library_preferences"), playback = false).toString(),
            )
            File(workspace, PlaybackPreferencesFile).writeText(
                BackupPreferences.export(storage.preferences("playback"), playback = true).toString(),
            )
            updateSignatures(database)
            ZipOutputStream(checkNotNull(resolver.openOutputStream(uri, "wt")).buffered()).use { zip ->
                for (name in archiveLimits.keys) {
                    ensureActive()
                    val file = File(workspace, name)
                    check(file.length() <= archiveLimits.getValue(name))
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                        while (true) {
                            ensureActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            zip.write(buffer, 0, size)
                        }
                    }
                    zip.closeEntry()
                }
            }
        } finally {
            workspace.deleteRecursively()
        }
    }

    suspend fun prepareRestore(uri: Uri): BackupPreview = withContext(Dispatchers.IO) {
        val workspace = newWorkspace()
        val storage = PlayerStorage.open(context, UUID.randomUUID().toString())
        try {
            extract(uri, workspace)
            val manifest = JSONObject(File(workspace, ManifestFile).readText())
            require(manifest.getString("format") == Format && manifest.getInt("version") == Version)
            val sameInstallation = manifest.getString("installation") == PlayerStorage.installationId(context)
            val target = context.getDatabasePath(storage.databaseName)
            target.parentFile?.mkdirs()
            val snapshot = File(workspace, DatabaseFile)
            DataInputStream(snapshot.inputStream()).use { input ->
                val header = ByteArray(16)
                input.readFully(header)
                require(header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)))
            }
            check(snapshot.renameTo(target))
            verifyDatabase(storage)
            markUnavailable(target, sameInstallation)
            importPreferences(storage, workspace, sameInstallation)
            SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                BackupPreview(
                    storage = storage,
                    createdAt = manifest.getLong("createdAt"),
                    songs = database.count("SELECT COUNT(*) FROM tracks WHERE id NOT IN (SELECT oldTrackId FROM track_redirects)"),
                    playlists = database.count("SELECT COUNT(*) FROM playlists"),
                    filesToReconnect = database.count(
                        """
                        SELECT COUNT(*) FROM audio_files
                        WHERE uri LIKE 'universe-library:%' AND EXISTS (
                            SELECT 1 FROM tracks WHERE tracks.audioFileId = audio_files.id
                                AND tracks.id NOT IN (SELECT oldTrackId FROM track_redirects)
                        )
                        """.trimIndent(),
                    ),
                )
            }
        } catch (error: Exception) {
            discard(storage)
            throw error
        } finally {
            workspace.deleteRecursively()
        }
    }

    fun discard(storage: PlayerStorage) {
        context.deleteDatabase(storage.databaseName)
        storage.deletePreferences("library_preferences")
        storage.deletePreferences("playback")
    }

    private fun newWorkspace(): File = Files.createTempDirectory(context.cacheDir.toPath(), "library-backup-").toFile()

    private suspend fun extract(uri: Uri, workspace: File) = withContext(Dispatchers.IO) {
        val seen = mutableSetOf<String>()
        ZipInputStream(checkNotNull(resolver.openInputStream(uri)).buffered()).use { zip ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory && seen.add(entry.name))
                val limit = archiveLimits[entry.name] ?: error("Unsupported backup entry")
                FileOutputStream(File(workspace, entry.name)).use { output ->
                    var length = 0L
                    while (true) {
                        ensureActive()
                        val size = zip.read(buffer)
                        if (size < 0) break
                        length += size
                        require(length <= limit)
                        output.write(buffer, 0, size)
                    }
                    output.fd.sync()
                }
                zip.closeEntry()
            }
        }
        require(seen == archiveLimits.keys)
    }

    private fun verifyDatabase(storage: PlayerStorage) {
        val database = Room.databaseBuilder(context, PlayerDatabase::class.java, storage.databaseName)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            val sqlite = database.openHelper.writableDatabase
            sqlite.query("SELECT 1 FROM sqlite_master WHERE type IN ('view', 'trigger') LIMIT 1").use { result ->
                check(!result.moveToNext())
            }
            sqlite.query("PRAGMA quick_check").use { result ->
                check(result.moveToNext() && result.getString(0) == "ok" && !result.moveToNext())
            }
            sqlite.query("PRAGMA foreign_key_check").use { result ->
                check(!result.moveToNext())
            }
        } finally {
            database.close()
        }
    }

    private suspend fun updateSignatures(file: File) = withContext(Dispatchers.IO) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            val rows = database.files()
            database.beginTransaction()
            try {
                for (row in rows) {
                    ensureActive()
                    if (row.uri.startsWith(UnavailableAudioPrefix)) continue
                    val signature = identity.reconnectSignature(Uri.parse(row.uri)) ?: row.signature
                    database.execSQL("UPDATE audio_files SET reconnectSignature = ? WHERE id = ?", arrayOf(signature, row.id))
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
    }

    private suspend fun markUnavailable(file: File, sameInstallation: Boolean) = withContext(Dispatchers.IO) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            val rows = database.files()
            database.beginTransaction()
            try {
                for (row in rows) {
                    ensureActive()
                    if (row.uri.startsWith(UnavailableAudioPrefix)) continue
                    val uri = Uri.parse(row.uri)
                    if (sameInstallation && uri.scheme == "content" && identity.canRead(uri) &&
                        (uri.authority != MediaStore.AUTHORITY || database.existingMediaAlias(row.id, uri))
                    ) continue
                    database.execSQL(
                        """
                        UPDATE audio_files SET uri = 'universe-library:' || lower(hex(id)),
                            sourceAuthority = '', volumeName = '', documentId = ''
                        WHERE id = ?
                        """,
                        arrayOf(row.id),
                    )
                    database.execSQL("DELETE FROM audio_file_aliases WHERE audioFileId = ?", arrayOf(row.id))
                }
                if (!sameInstallation) database.delete("playlist_sync_links", null, null)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
    }

    private fun SQLiteDatabase.existingMediaAlias(id: ByteArray, uri: Uri): Boolean {
        val current = identity.aliasesFor(uri).singleOrNull()?.takeIf { Uri.parse(it).getQueryParameter("catalog") != null }
            ?: return false
        return rawQuery(
            "SELECT 1 FROM audio_file_aliases WHERE uri = ? AND hex(audioFileId) = ?",
            arrayOf(current, id.joinToString("") { "%02X".format(it) }),
        ).use { it.moveToNext() }
    }

    private fun importPreferences(storage: PlayerStorage, workspace: File, sameInstallation: Boolean) {
        val playback = JSONObject(File(workspace, PlaybackPreferencesFile).readText())
        val playbackEditor = storage.preferences("playback").edit().clear()
        BackupPreferences.restore(playback, playbackEditor, playback = true)
        check(playbackEditor.putBoolean("progress_playing", false).commit())

        val settings = JSONObject(File(workspace, LibraryPreferencesFile).readText())
        val access = if (sameInstallation) resolver.persistedUriPermissions else emptyList()
        val folders = settings.optJSONArray("folders")
        if (folders != null) {
            val readable = access.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
            settings.put("folders", JSONArray((0 until folders.length()).map(folders::getString).filter { it in readable }))
        }
        val syncTree = settings.optString("playlist_sync_tree")
        if (access.none { it.isReadPermission && it.isWritePermission && it.uri.toString() == syncTree }) {
            settings.remove("playlist_sync_tree")
            settings.remove("playlist_sync_folder_name")
        }
        val settingsEditor = storage.preferences("library_preferences").edit().clear()
        BackupPreferences.restore(settings, settingsEditor, playback = false)
        check(settingsEditor.putBoolean("migrated_recent", true).putBoolean("playlist_sync_automatic", false).commit())
    }

    private fun SQLiteDatabase.count(query: String): Int = rawQuery(query, null).use { cursor ->
        check(cursor.moveToNext())
        cursor.getInt(0)
    }

    private fun SQLiteDatabase.files(): List<StoredFile> = rawQuery(
        "SELECT id, uri, reconnectSignature FROM audio_files",
        null,
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(StoredFile(cursor.getBlob(0), cursor.getString(1), cursor.getString(2)))
        }
    }

    private data class StoredFile(val id: ByteArray, val uri: String, val signature: String)

    private companion object {
        const val Format = "UniversePlayer Library"
        const val Version = 1
        const val DatabaseFile = "library.sqlite"
        const val ManifestFile = "manifest.json"
        const val LibraryPreferencesFile = "library-settings.json"
        const val PlaybackPreferencesFile = "playback-settings.json"
        val archiveLimits = mapOf(
            ManifestFile to 8_192L,
            DatabaseFile to 512L * 1024 * 1024,
            LibraryPreferencesFile to 32L * 1024 * 1024,
            PlaybackPreferencesFile to 32L * 1024 * 1024,
        )
    }
}
