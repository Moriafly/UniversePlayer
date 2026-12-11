package com.moriafly.universeplayer.data.library

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import com.moriafly.universeplayer.playback.MeasuredReplayGain
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class EditableTag(val property: String) {
    TITLE("TITLE"),
    ARTIST("ARTIST"),
    ALBUM("ALBUM"),
    ALBUM_ARTIST("ALBUMARTIST"),
    GENRE("GENRE"),
    DATE("DATE"),
}

internal sealed interface CoverEdit {
    data object Keep : CoverEdit
    data object Remove : CoverEdit
    data class Replace(val uri: Uri) : CoverEdit
}

internal data class TagChanges(
    val fields: Map<EditableTag, String> = emptyMap(),
    val cover: CoverEdit = CoverEdit.Keep,
)

internal class TrackTagEditor(context: Context) {
    private val resolver = context.contentResolver
    private val recoveryDirectory = context.noBackupFilesDir

    suspend fun readFields(uri: Uri): Map<EditableTag, String> = withContext(Dispatchers.IO) {
        val properties = checkNotNull(resolver.openFileDescriptor(uri, "r")).use {
            checkNotNull(TagLib.getMetadata(it.detachFd(), readPictures = false)).propertyMap
        }
        EditableTag.entries.associateWith { properties[it.property]?.firstOrNull().orEmpty() }
    }

    fun isSameDocument(original: Uri, selected: Uri): Boolean =
        original == selected ||
            (original.authority == selected.authority && runCatching {
                DocumentsContract.getDocumentId(original) == DocumentsContract.getDocumentId(selected)
            }.getOrDefault(false))

    suspend fun write(uri: Uri, extension: String, changes: TagChanges) = withContext(Dispatchers.IO) {
        val replacement = (changes.cover as? CoverEdit.Replace)?.let { readPicture(it.uri) }
        writeFile(uri, extension) { copy ->
            val fields = changes.fields.mapKeys { (field, _) -> field.property }
            editCopy(copy, fields, changes.cover, replacement)
        }
        Unit
    }

    suspend fun writeReplayGain(
        source: Uri,
        writable: Uri,
        extension: String,
        expected: AudioFileStamp,
        adjustment: MeasuredReplayGain,
    ): Boolean = withContext(Dispatchers.IO) {
        check(isSameDocument(source, writable))
        fun verifyVersion() {
            if (!expected.isKnown || resolver.audioFileStamp(source) != expected) throw AudioFileChanged()
        }
        verifyVersion()
        writeFile(writable, extension, validate = ::verifyVersion) { copy ->
            if (copy.length() != expected.sizeBytes) throw AudioFileChanged()
            editCopy(copy, adjustment.fileTags(copy), CoverEdit.Keep, replacement = null)
        }
    }

    private fun writeFile(
        uri: Uri,
        extension: String,
        validate: () -> Unit = {},
        edit: (File) -> Boolean,
    ): Boolean {
        require(extension.length in 1..12 && extension.all { it.isLetterOrDigit() })
        openForWrite(uri).use { target ->
            check(OsConstants.S_ISREG(Os.fstat(target.fileDescriptor).st_mode))
            val directory = Files.createTempDirectory(recoveryDirectory.toPath(), "tag-edit-").toFile()
            val backup = directory.resolve("original.$extension")
            val edited = directory.resolve("edited.$extension")
            var keepBackup = false
            try {
                target.readFromStart { input ->
                    backup.outputStream().use { output -> input.copyTo(output) }
                }
                backup.copyTo(edited)
                if (!edit(edited)) return false
                validate()
                check(backup.inputStream().use { it.digest() }.contentEquals(target.readFromStart { it.digest() })) {
                    "The audio file changed during editing"
                }
                try {
                    target.replaceWith(edited)
                    check(edited.inputStream().use { it.digest() }.contentEquals(target.readFromStart { it.digest() }))
                } catch (writeError: Exception) {
                    try {
                        target.replaceWith(backup)
                        check(backup.inputStream().use { it.digest() }.contentEquals(target.readFromStart { it.digest() }))
                    } catch (recoveryError: Exception) {
                        keepBackup = true
                        writeError.addSuppressed(recoveryError)
                        throw OriginalAudioBackupRetained(writeError)
                    }
                    throw writeError
                }
                return true
            } finally {
                if (keepBackup) edited.delete() else directory.deleteRecursively()
            }
        }
    }

    private fun openForWrite(uri: Uri): ParcelFileDescriptor = try {
        checkNotNull(resolver.openFileDescriptor(uri, "rw"))
    } catch (error: SecurityException) {
        throw TagWriteAccessRequired(error)
    } catch (error: FileNotFoundException) {
        // Document providers may report a denied write as a file-open error.
        val read = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (read == null) throw error
        read.close()
        throw TagWriteAccessRequired(error)
    }

    private fun editCopy(file: File, fields: Map<String, String>, cover: CoverEdit, replacement: Picture?): Boolean {
        var updated = cover != CoverEdit.Keep
        if (fields.isNotEmpty()) {
            val properties = file.useTagDescriptor { checkNotNull(TagLib.getMetadata(it, false)).propertyMap }
            val edits = fields.filter { (key, value) ->
                val current = properties[key]
                if (value.isBlank()) current != null else current?.singleOrNull() != value
            }
            if (edits.isNotEmpty()) {
                edits.forEach { (key, value) ->
                    if (value.isBlank()) properties.remove(key)
                    else properties[key] = arrayOf(value)
                }
                check(file.useTagDescriptor(writable = true) { TagLib.savePropertyMap(it, properties) })
                updated = true
            }
        }

        if (cover != CoverEdit.Keep) {
            val pictures = file.useTagDescriptor(block = TagLib::getPictures)
            val front = pictures.indexOfFirst { it.pictureType == FRONT_COVER }.takeIf { it >= 0 }
                ?: pictures.indices.firstOrNull()
            val kept = pictures.filterIndexed { index, _ -> index != front }
            val desired = listOfNotNull(replacement) + kept
            check(file.useTagDescriptor(writable = true) { TagLib.savePictures(it, desired.toTypedArray()) })
            val saved = file.useTagDescriptor(block = TagLib::getPictures)
            check(saved.map(Picture::data).let { actual ->
                actual.size == desired.size && desired.zip(actual).all { (expected, bytes) ->
                    expected.data.contentEquals(bytes)
                }
            }) { "The file format did not preserve the requested pictures" }
        }

        if (fields.isNotEmpty() && updated) {
            val saved = file.useTagDescriptor { checkNotNull(TagLib.getMetadata(it, false)).propertyMap }
            check(fields.all { (key, value) ->
                if (value.isBlank()) saved[key].isNullOrEmpty() else saved[key]?.singleOrNull() == value
            }) { "The file format did not preserve the requested tags" }
        }
        return updated
    }

    private fun readPicture(uri: Uri): Picture {
        val bytes = checkNotNull(resolver.openInputStream(uri)).use { it.readNBytes(MAX_ARTWORK_BYTES + 1) }
        require(bytes.size in 1..MAX_ARTWORK_BYTES)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(options.outWidth > 0 && options.outHeight > 0)
        val mimeType = options.outMimeType
        require(mimeType == "image/jpeg" || mimeType == "image/png")
        return Picture(bytes, "", FRONT_COVER, mimeType)
    }

    private fun <T> File.useTagDescriptor(writable: Boolean = false, block: (Int) -> T): T {
        val access = if (writable) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY
        // The native TagLib FileStream takes ownership of the transferred descriptor.
        return ParcelFileDescriptor.open(this, access).use { block(it.detachFd()) }
    }

    private fun <T> ParcelFileDescriptor.readFromStart(block: (InputStream) -> T): T {
        Os.lseek(fileDescriptor, 0, OsConstants.SEEK_SET)
        return ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fileDescriptor)).use(block)
    }

    private fun ParcelFileDescriptor.replaceWith(file: File) {
        Os.lseek(fileDescriptor, 0, OsConstants.SEEK_SET)
        ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fileDescriptor)).use { output ->
            file.inputStream().use { it.copyTo(output) }
            Os.ftruncate(output.fd, file.length())
            output.fd.sync()
        }
    }

    private fun InputStream.digest(): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = read(buffer)
            if (count == -1) return digest.digest()
            digest.update(buffer, 0, count)
        }
    }

    private companion object {
        const val FRONT_COVER = "Front Cover"
        const val MAX_ARTWORK_BYTES = 16 * 1024 * 1024
    }
}

internal class OriginalAudioBackupRetained(cause: Throwable) : Exception(cause)
internal class TagWriteAccessRequired(cause: Throwable) : Exception(cause)
internal class AudioFileChanged : Exception()
