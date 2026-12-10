package com.moriafly.universeplayer.data.metadata

/**
 * 具体发行版的标签、标识和封面引用
 * 日期保留来源精度，未知碟数或曲目总数用 0 表示
 */
internal data class AlbumTags(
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
) {
    init {
        require(discTotal >= 0)
        require(trackTotal >= 0)
    }

    companion object {
        val Unknown = AlbumTags(
            sortTitle = "",
            subtitle = "",
            edition = "",
            releaseDate = "",
            originalReleaseDate = "",
            releaseCountryCode = "",
            releaseType = "",
            releaseStatus = "",
            label = "",
            catalogNumber = "",
            barcode = "",
            mediumFormat = "",
            packaging = "",
            discTotal = 0,
            trackTotal = 0,
            compilation = TagState.UNKNOWN,
            copyright = "",
            phonogramCopyright = "",
            description = "",
            artworkUri = "",
            musicBrainzReleaseId = "",
            musicBrainzReleaseGroupId = "",
            discogsReleaseId = "",
        )
    }
}
