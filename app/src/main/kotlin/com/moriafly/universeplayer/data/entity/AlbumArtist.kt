package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import com.moriafly.universeplayer.data.metadata.ArtistCreditRole
import java.util.UUID

@Entity(
    tableName = "album_artists",
    primaryKeys = ["albumId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = Album::class,
            parentColumns = ["id"],
            childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Artist::class,
            parentColumns = ["id"],
            childColumns = ["artistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["artistId", "albumId"])],
)
internal data class AlbumArtist(
    val albumId: UUID,
    val artistId: UUID,
    val position: Int,
    val creditedName: String,
    val role: ArtistCreditRole,
    val instrument: String,
    val joinPhrase: String,
)
