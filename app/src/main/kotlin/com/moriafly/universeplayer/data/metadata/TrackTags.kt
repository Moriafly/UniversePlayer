package com.moriafly.universeplayer.data.metadata

/**
 * 曲目的文件标签、作品描述和外部标识
 * 日期可按来源保留到年、月或日，歌词按原始内容保存
 */
internal data class TrackTags(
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
) {
    init {
        require(movementNumber >= 0)
        require(movementCount >= 0)
        require(tempoBpm.isFinite() && tempoBpm >= 0.0)
    }

    companion object {
        val Unknown = TrackTags(
            sortTitle = "",
            subtitle = "",
            versionName = "",
            workTitle = "",
            movementTitle = "",
            movementNumber = 0,
            movementCount = 0,
            grouping = "",
            mood = "",
            languageCode = "",
            recordingDate = "",
            originalReleaseDate = "",
            explicitContent = TagState.UNKNOWN,
            lyrics = "",
            synchronizedLyrics = "",
            comment = "",
            description = "",
            tempoBpm = 0.0,
            musicalKey = "",
            isrc = "",
            musicBrainzTrackId = "",
            musicBrainzRecordingId = "",
            musicBrainzWorkId = "",
            acoustId = "",
            chromaprint = "",
            copyright = "",
            artworkUri = "",
        )
    }
}
