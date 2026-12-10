package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.moriafly.universeplayer.data.metadata.AudioCompression
import com.moriafly.universeplayer.data.metadata.TagState
import java.util.UUID

@Entity(
    tableName = "tracks",
    foreignKeys = [
        ForeignKey(
            entity = AudioFile::class,
            parentColumns = ["id"],
            childColumns = ["audioFileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["audioFileId", "sourceStreamIndex", "startPositionMillis"], unique = true),
        Index(value = ["addedAtEpochMillis", "id"]),
    ],
)
internal data class Track(
    @PrimaryKey val id: UUID,
    val audioFileId: UUID,
    val title: String,
    val sourceStreamIndex: Int,
    val startPositionMillis: Long,
    val durationMillis: Long,
    val addedAtEpochMillis: Long,
    val codecName: String,
    val codecProfile: String,
    val sampleFormat: String,
    val compression: AudioCompression,
    val sampleRateHz: Int,
    val channelCount: Int,
    val channelLayout: String,
    val bitsPerSample: Int,
    val bitRateBps: Long,
    val totalSamples: Long,
    val encoder: String,
    val sortTitle: String,
    val subtitle: String,
    val versionName: String,
    val workTitle: String,
    val movementTitle: String,
    val movementNumber: Int,
    val movementCount: Int,
    val grouping: String,
    val mood: String,
    val languageCode: String,
    val recordingDate: String,
    val originalReleaseDate: String,
    val explicitContent: TagState,
    val lyrics: String,
    val synchronizedLyrics: String,
    val comment: String,
    val description: String,
    val tempoBpm: Double,
    val musicalKey: String,
    val isrc: String,
    val musicBrainzTrackId: String,
    val musicBrainzRecordingId: String,
    val musicBrainzWorkId: String,
    val acoustId: String,
    val chromaprint: String,
    val copyright: String,
    val artworkUri: String,
    val hasReplayGain: Boolean,
    val replayGainDb: Double,
    val hasReplayGainPeak: Boolean,
    val replayGainPeak: Double,
    val hasR128Gain: Boolean,
    val r128GainQ8: Int,
)
