package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "recent_audio")
internal data class RecentAudio(
    @PrimaryKey val id: UUID,
    val uri: String,
    val displayName: String,
    val openedAtEpochMillis: Long,
) {
    companion object {
        val ID: UUID = UUID.fromString("1ac90f6a-4120-42bf-8c04-68634c174ce5")
    }
}
