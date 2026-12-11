package com.moriafly.universeplayer.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "audio_files",
    indices = [Index(value = ["uri"], unique = true), Index("reconnectSignature")],
)
internal data class AudioFile(
    @PrimaryKey val id: UUID,
    val uri: String,
    val displayName: String,
    val relativePath: String,
    val sourceAuthority: String,
    val volumeName: String,
    val documentId: String,
    val mimeType: String,
    val containerFormat: String,
    val tagFormat: String,
    val tagEncoding: String,
    val sizeBytes: Long,
    val createdAtEpochMillis: Long,
    val modifiedAtEpochMillis: Long,
    val scannedAtEpochMillis: Long,
    val contentSha256: String,
    val eTag: String,
    @ColumnInfo(defaultValue = "''")
    val reconnectSignature: String = "",
)
