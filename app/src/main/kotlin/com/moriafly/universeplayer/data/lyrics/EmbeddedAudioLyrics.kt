package com.moriafly.universeplayer.data.lyrics

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.kyant.taglib.TagLib
import com.moriafly.universeplayer.lyrics.readEmbeddedId3Lyrics
import java.io.File
import java.io.IOException

// TagLib format-to-property mapping: https://taglib.org/api/p_propertymapping.html
private val embeddedAudioExtensions = setOf("mp3", "flac", "wav", "ogg", "opus", "m4a", "aac", "ape", "wma", "aiff", "aif")

internal fun readEmbeddedAudioLyrics(
    resolver: ContentResolver,
    uri: Uri,
    displayName: String? = null,
): String? = readEmbeddedAudioLyrics(
    displayName ?: uri.lastPathSegment,
    open = { resolver.openFileDescriptor(uri, "r") },
)

internal fun readEmbeddedAudioLyrics(file: File): String? = readEmbeddedAudioLyrics(file.name) {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
}

private inline fun readEmbeddedAudioLyrics(name: String?, open: () -> ParcelFileDescriptor?): String? {
    if (name != null && name.substringAfterLast('.', "").lowercase() !in embeddedAudioExtensions) return null
    val nativeId3 = try {
        open()?.let { descriptor ->
            // AutoCloseInputStream owns this platform descriptor; the parser never closes its channel.
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                // A FileInputStream-derived platform wrapper shares the same channel.
                readEmbeddedId3Lyrics(input.channel)
            }
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null }
    nativeId3?.synchronized?.let { return it }
    val mapped = try {
        val tagLib = TagLib // Initialize JNI before transferring ownership of the descriptor.
        open()?.use { descriptor ->
            // TagLib's native FileStream owns the detached fd, same contract as TrackTagEditor.
            val properties = tagLib.getMetadata(descriptor.detachFd(), readPictures = false)?.propertyMap
            if (properties == null) null else {
                val candidates = sequence {
                    for (key in listOf("SYNCEDLYRICS", "SYNCHRONIZEDLYRICS", "LYRICS", "UNSYNCEDLYRICS", "UNSYNCHRONIZEDLYRICS", "WM/LYRICS")) {
                        yieldAll(properties[key]?.asSequence().orEmpty())
                    }
                    for ((key, values) in properties) {
                        if (key.startsWith("LYRICS:", ignoreCase = true)) yieldAll(values.asSequence())
                    }
                }
                candidates.firstNotNullOfOrNull { value ->
                    if (value.length > 1_048_576 || '\u0000' in value) null
                    else value.trim('\uFEFF', ' ', '\r', '\n', '\t').takeIf { it.isNotBlank() }
                }
            }
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: LinkageError) { null }
    return mapped ?: nativeId3?.unsynchronized
}
