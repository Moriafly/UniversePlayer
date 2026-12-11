package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "listening_sessions")
internal data class ListeningSession(
    @PrimaryKey val id: UUID,
    val trackId: UUID,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: UUID?,
    val qualifiedAt: Long? = null,
    val completedAt: Long? = null,
)

@Entity(
    tableName = "listening_spans",
    foreignKeys = [
        ForeignKey(
            entity = ListeningSession::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId"), Index("endedAt")],
)
internal data class ListeningSpan(
    @PrimaryKey val id: UUID,
    val sessionId: UUID,
    val startedAt: Long,
    val endedAt: Long,
)
