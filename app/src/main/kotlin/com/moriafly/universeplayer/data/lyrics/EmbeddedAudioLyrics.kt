package com.moriafly.universeplayer.data.lyrics

import android.content.ContentResolver
import android.net.Uri
import com.kyant.taglib.TagLib

internal val embeddedAudioExtensions = setOf(
    "mp3", "aac", "flac", "ogg", "oga", "opus", "m4a", "wav", "aif", "aiff", "ape", "wma",
)

// Never fall back to treating the audio bytes as lyrics, even for small or untagged files.
internal fun readEmbeddedAudioLyrics(resolver: ContentResolver, uri: Uri): String? {
    // Initialize JNI before transferring descriptor ownership.
    val tagLib = try {
        TagLib
    } catch (_: LinkageError) {
        return null
    }
    val tags = resolver.openFileDescriptor(uri, "r")?.use {
        // TagLib closes the detached descriptor, as in TrackTagEditor.
        tagLib.getMetadata(it.detachFd(), readPictures = false)?.propertyMap
    } ?: return null
    return embeddedLyrics(tags)
}

private val lyricKeys = listOf(
    "SYNCEDLYRICS", "SYNCHRONIZEDLYRICS", "LYRICS", "UNSYNCEDLYRICS", "UNSYNCHRONIZEDLYRICS", "USLT", "WM/LYRICS",
)

internal fun embeddedLyrics(tags: Map<String, Array<String>>): String? {
    // ID3 USLT frames with a description may be exposed as LYRICS:<description>.
    val values = sequence {
        for (key in lyricKeys) tags[key]?.let { yieldAll(it.asSequence()) }
        for ((key, texts) in tags) if (key.startsWith("LYRICS:")) yieldAll(texts.asSequence())
    }
    return values.firstNotNullOfOrNull { text ->
        if ('\u0000' in text || !lyricSourceFits(text)) null
        else text.removePrefix("\uFEFF").takeUnless { it.isBlank() }
    }
}
