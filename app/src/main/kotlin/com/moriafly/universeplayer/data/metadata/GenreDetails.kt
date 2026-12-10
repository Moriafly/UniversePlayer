package com.moriafly.universeplayer.data.metadata

/**
 * 由来源提供的流派描述与外部标识
 */
internal data class GenreDetails(
    val displaySortName: String,
    val description: String,
    val musicBrainzGenreId: String,
    val wikidataId: String,
) {
    companion object {
        val Unknown = GenreDetails(
            displaySortName = "",
            description = "",
            musicBrainzGenreId = "",
            wikidataId = "",
        )
    }
}
