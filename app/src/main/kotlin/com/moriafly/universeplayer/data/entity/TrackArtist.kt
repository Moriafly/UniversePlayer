package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import com.moriafly.universeplayer.data.metadata.ArtistCreditRole
import java.util.UUID

@Entity(
    tableName = "track_artists",
    primaryKeys = ["trackId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = Track::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Artist::class,
            parentColumns = ["id"],
            childColumns = ["artistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["artistId", "trackId"])],
)
internal data class TrackArtist(
    val trackId: UUID,
    val artistId: UUID,
    val position: Int,
    val creditedName: String,
    val role: ArtistCreditRole,
    val instrument: String,
    val joinPhrase: String,
)
