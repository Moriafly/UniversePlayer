package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "genres",
    indices = [Index(value = ["normalizedName"], unique = true)],
)
internal data class Genre(
    @PrimaryKey val id: UUID,
    val normalizedName: String,
    val name: String,
    val displaySortName: String,
    val description: String,
    val musicBrainzGenreId: String,
    val wikidataId: String,
)
