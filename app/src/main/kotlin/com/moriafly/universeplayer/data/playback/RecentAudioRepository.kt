package com.moriafly.universeplayer.data.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.RecentAudio
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object RecentAudioRepository {
    private val writes = Mutex()

    suspend fun get(context: Context): RecentAudio? =
        PlayerDatabase.getInstance(context).recentAudioDao().get(RecentAudio.ID)

    fun hasReadGrant(context: Context, uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    suspend fun save(context: Context, uri: Uri, displayName: String) = writes.withLock {
        val dao = PlayerDatabase.getInstance(context).recentAudioDao()
        val resolver = context.contentResolver
        val previous = dao.get(RecentAudio.ID)?.uri?.toUri()
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        dao.save(
            RecentAudio(
                id = RecentAudio.ID,
                uri = uri.toString(),
                displayName = displayName,
                openedAtEpochMillis = System.currentTimeMillis(),
            )
        )
        if (previous != null && previous != uri && hasReadGrant(context = context, uri = previous)) {
            resolver.releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
