package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "artists",
    indices = [Index(value = ["identityKey"], unique = true)],
)
internal data class Artist(
    @PrimaryKey val id: UUID,
    val identityKey: String,
    val name: String,
    val sortName: String,
    val nativeName: String,
    val artistType: String,
    val disambiguation: String,
    val biography: String,
    val countryCode: String,
    val area: String,
    val beginDate: String,
    val endDate: String,
    val beginArea: String,
    val endArea: String,
    val officialWebsite: String,
    val artworkUri: String,
    val musicBrainzArtistId: String,
    val discogsArtistId: String,
    val wikidataId: String,
)
