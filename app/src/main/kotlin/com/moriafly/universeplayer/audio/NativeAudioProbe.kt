package com.moriafly.universeplayer.audio

import android.content.ContentResolver
import android.net.Uri
import androidx.annotation.Keep
import java.io.IOException

@Keep
internal object NativeAudioProbe {
    init {
        System.loadLibrary("universe_player_core")
    }

    fun detect(contentResolver: ContentResolver, uri: Uri): Boolean = try {
        contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            descriptor.statSize >= 0 && hasAudioStream(descriptor.fd)
        } == true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private external fun hasAudioStream(fd: Int): Boolean
}
