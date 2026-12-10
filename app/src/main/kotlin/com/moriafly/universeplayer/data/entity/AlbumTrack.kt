package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "album_tracks",
    foreignKeys = [
        ForeignKey(
            entity = Track::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Album::class,
            parentColumns = ["id"],
            childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["albumId", "discNumber", "trackNumber", "trackId"])],
)
internal data class AlbumTrack(
    @PrimaryKey val trackId: UUID,
    val albumId: UUID,
    val discNumber: Int,
    val trackNumber: Int,
    val printedTrackNumber: String,
    val discTitle: String,
)
