package com.moriafly.universeplayer.data.metadata

/**
 * 文件位置、容器及扫描元数据
 * 未取得文本时用空字符串，未取得文件大小或时间戳时用 0
 * 三个时间戳均为 Unix 毫秒，文件大小以字节为单位
 */
internal data class AudioFileDetails(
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
) {
    init {
        require(sizeBytes >= 0)
        require(createdAtEpochMillis >= 0)
        require(modifiedAtEpochMillis >= 0)
        require(scannedAtEpochMillis >= 0)
    }

    companion object {
        val Unknown = AudioFileDetails(
            displayName = "",
            relativePath = "",
            sourceAuthority = "",
            volumeName = "",
            documentId = "",
            mimeType = "",
            containerFormat = "",
            tagFormat = "",
            tagEncoding = "",
            sizeBytes = 0,
            createdAtEpochMillis = 0,
            modifiedAtEpochMillis = 0,
            scannedAtEpochMillis = 0,
            contentSha256 = "",
            eTag = "",
        )
    }
}
