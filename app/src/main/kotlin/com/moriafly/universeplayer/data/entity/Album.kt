package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.moriafly.universeplayer.data.metadata.TagState
import java.util.UUID

@Entity(
    tableName = "albums",
    indices = [Index(value = ["identityKey"], unique = true)],
)
internal data class Album(
    @PrimaryKey val id: UUID,
    val identityKey: String,
    val title: String,
    val releaseYear: Int,
    val sortTitle: String,
    val subtitle: String,
    val edition: String,
    val releaseDate: String,
    val originalReleaseDate: String,
    val releaseCountryCode: String,
    val releaseType: String,
    val releaseStatus: String,
    val label: String,
    val catalogNumber: String,
    val barcode: String,
    val mediumFormat: String,
    val packaging: String,
    val discTotal: Int,
    val trackTotal: Int,
    val compilation: TagState,
    val copyright: String,
    val phonogramCopyright: String,
    val description: String,
    val artworkUri: String,
    val musicBrainzReleaseId: String,
    val musicBrainzReleaseGroupId: String,
    val discogsReleaseId: String,
    val hasReplayGain: Boolean,
    val replayGainDb: Double,
    val hasReplayGainPeak: Boolean,
    val replayGainPeak: Double,
    val hasR128Gain: Boolean,
    val r128GainQ8: Int,
)
