package com.moriafly.universeplayer.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * 用户保存的曲目状态，独立于每次文件扫描的元数据
 *
 * @property rating 0 表示未评分，1 到 100 表示实际分值
 * @property resumePositionMillis 相对曲目起点的续播位置，单位为毫秒
 */
@Entity(
    tableName = "track_user_state",
    foreignKeys = [
        ForeignKey(
            entity = Track::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class TrackUserState(
    @PrimaryKey val trackId: UUID,
    val isFavorite: Boolean,
    val rating: Int,
    val playCount: Long,
    val skipCount: Long,
    val cumulativePlayedMillis: Long,
    val firstPlayedAtEpochMillis: Long,
    val lastPlayedAtEpochMillis: Long,
    val lastSkippedAtEpochMillis: Long,
    val resumePositionMillis: Long,
    val notes: String,
) {
    init {
        require(rating in 0..100)
        require(playCount >= 0)
        require(skipCount >= 0)
        require(cumulativePlayedMillis >= 0)
        require(firstPlayedAtEpochMillis >= 0)
        require(lastPlayedAtEpochMillis == 0L || lastPlayedAtEpochMillis >= firstPlayedAtEpochMillis)
        require(lastSkippedAtEpochMillis >= 0)
        require(resumePositionMillis >= 0)
    }
}
