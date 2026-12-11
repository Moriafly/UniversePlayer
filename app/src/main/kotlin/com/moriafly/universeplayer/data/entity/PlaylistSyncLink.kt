package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.Index
import java.util.UUID

@Entity(
    tableName = "playlist_sync_links",
    primaryKeys = ["folderUri", "relativePath"],
    indices = [Index(value = ["folderUri", "playlistId"], unique = true)],
)
internal data class PlaylistSyncLink(
    val folderUri: String,
    val relativePath: String,
    val documentId: String,
    val playlistId: UUID,
    val localRevision: String,
    val fileRevision: String,
)
