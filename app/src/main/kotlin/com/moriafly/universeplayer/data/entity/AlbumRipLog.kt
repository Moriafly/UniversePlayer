package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import java.util.UUID

@Entity(
    tableName = "album_rip_logs",
    primaryKeys = ["albumId", "sourceUri"],
    foreignKeys = [
        ForeignKey(
            entity = Album::class,
            parentColumns = ["id"],
            childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class AlbumRipLog(
    val albumId: UUID,
    val sourceUri: String,
    val fileName: String,
    val text: String,
)
