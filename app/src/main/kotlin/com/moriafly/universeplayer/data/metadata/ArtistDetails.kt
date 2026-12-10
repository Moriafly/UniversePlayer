package com.moriafly.universeplayer.data.metadata

/**
 * 艺术家的资料、地区、时间和可用于消歧的外部标识
 */
internal data class ArtistDetails(
    val sortName: String,
    val nativeName: String,
    val artistType: String,
    val disambiguation: String,
    val biography: String,
    val countryCode: String,
    val area: String,
    val beginDate: String,
    val endDate: String,
    val beginArea: String,
    val endArea: String,
    val officialWebsite: String,
    val artworkUri: String,
    val musicBrainzArtistId: String,
    val discogsArtistId: String,
    val wikidataId: String,
) {
    companion object {
        val Unknown = ArtistDetails(
            sortName = "",
            nativeName = "",
            artistType = "",
            disambiguation = "",
            biography = "",
            countryCode = "",
            area = "",
            beginDate = "",
            endDate = "",
            beginArea = "",
            endArea = "",
            officialWebsite = "",
            artworkUri = "",
            musicBrainzArtistId = "",
            discogsArtistId = "",
            wikidataId = "",
        )
    }
}
