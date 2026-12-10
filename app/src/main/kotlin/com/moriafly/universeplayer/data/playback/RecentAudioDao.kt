package com.moriafly.universeplayer.data.playback

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.moriafly.universeplayer.data.entity.RecentAudio
import java.util.UUID

@Dao
internal interface RecentAudioDao {
    @Query("SELECT * FROM recent_audio WHERE id = :id")
    suspend fun get(id: UUID): RecentAudio?

    @Upsert
    suspend fun save(recentAudio: RecentAudio)
}
