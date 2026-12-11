package com.moriafly.universeplayer.data

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import org.json.JSONObject

/**
 * A profile owns one database and its preferences. A restore prepares another profile
 * while this process continues using its current files.
 */
internal class PlayerStorage private constructor(
    private val context: Context,
    val profile: String,
) {
    val databaseName: String get() = name("player") + ".db"

    fun preferences(base: String): SharedPreferences = context.getSharedPreferences(name(base), Context.MODE_PRIVATE)

    fun deletePreferences(base: String): Boolean = context.deleteSharedPreferences(name(base))

    fun files(base: String): File = File(context.filesDir, name(base))

    private fun name(base: String): String = if (profile == OriginalProfile) base else "$base-$profile"

    companion object {
        private const val OriginalProfile = "original"

        @Volatile
        private var current: PlayerStorage? = null

        fun active(context: Context): PlayerStorage = current ?: synchronized(this) {
            current ?: open(context, readSelection(context).active).also { current = it }
        }

        fun open(context: Context, profile: String): PlayerStorage {
            require(profile == OriginalProfile || UUID.fromString(profile).toString() == profile)
            return PlayerStorage(context.applicationContext, profile)
        }

        @Synchronized
        fun select(context: Context, profile: String) {
            val old = readSelection(context)
            check(old.active != profile)
            check(context.getDatabasePath(open(context, profile).databaseName).isFile)
            write(selectionFile(context), JSONObject().put("active", profile).put("previous", old.active).toString())
            check(readSelection(context).active == profile)
        }

        fun previous(context: Context): PlayerStorage? =
            readSelection(context).previous?.let { open(context, it) }?.takeIf {
                context.getDatabasePath(it.databaseName).isFile
            }

        @Synchronized
        fun installationId(context: Context): String {
            val file = AtomicFile(File(context.noBackupFilesDir, "installation"))
            val existing = read(file)
            if (existing != null) return existing
            val id = UUID.randomUUID().toString()
            write(file, id)
            return id
        }

        private fun selectionFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "library_selection"))

        private fun readSelection(context: Context): Selection {
            val serialized = read(selectionFile(context)) ?: return Selection(OriginalProfile, null)
            val root = JSONObject(serialized)
            fun validProfile(value: String): String {
                require(value == OriginalProfile || UUID.fromString(value).toString() == value)
                return value
            }
            return Selection(validProfile(root.getString("active")), validProfile(root.getString("previous")))
        }

        private fun write(file: AtomicFile, content: String) {
            val stream = file.startWrite()
            try {
                stream.write(content.toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
            } catch (error: Exception) {
                file.failWrite(stream)
                throw error
            }
        }

        private fun read(file: AtomicFile): String? = try {
            file.readFully().decodeToString()
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            null
        }

        private data class Selection(val active: String, val previous: String?)
    }
}
