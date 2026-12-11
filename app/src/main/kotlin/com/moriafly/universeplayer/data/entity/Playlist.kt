package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverters
import com.moriafly.universeplayer.data.library.SmartPlaylistRuleConverter
import com.moriafly.universeplayer.data.library.SmartPlaylistRules
import java.util.UUID

@Entity(tableName = "playlists")
internal data class Playlist(
    @PrimaryKey val id: UUID,
    val name: String,
    @TypeConverters(SmartPlaylistRuleConverter::class)
    val smartRules: SmartPlaylistRules? = null,
)

@Entity(
    tableName = "playlist_entries",
    primaryKeys = ["playlistId", "trackId"],
    indices = [Index("trackId")],
    foreignKeys = [
        ForeignKey(
            entity = Playlist::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Track::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class PlaylistEntry(
    val playlistId: UUID,
    val trackId: UUID,
    val position: Long,
)
