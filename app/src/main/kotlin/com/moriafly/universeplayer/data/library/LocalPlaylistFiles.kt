package com.moriafly.universeplayer.data.library

import android.util.Base64
import com.moriafly.universeplayer.data.entity.Playlist
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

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
