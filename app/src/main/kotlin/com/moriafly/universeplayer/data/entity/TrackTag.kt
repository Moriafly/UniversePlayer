package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import java.util.UUID

@Entity(
    tableName = "track_tags",
    primaryKeys = ["trackId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = Track::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class TrackTag(
    val trackId: UUID,
    val position: Int,
    val namespace: String,
    val name: String,
    val value: String,
)
