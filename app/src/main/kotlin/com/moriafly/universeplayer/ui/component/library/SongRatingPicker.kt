package com.moriafly.universeplayer.ui.component.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioListRow

private const val RatingPointsPerStar = 20

@Composable
internal fun SongRatingPicker(rating: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    val selectedStars = if (rating == 0) 0 else ((rating + RatingPointsPerStar / 2) / RatingPointsPerStar).coerceAtLeast(1)
    ChoiceDialog(R.string.rate_song, onDismiss) {
        for (stars in 5 downTo 0) {
            item(key = stars) {
                GlasmioListRow(
                    title = if (stars == 0) stringResource(R.string.song_rating_none)
                    else pluralStringResource(R.plurals.song_rating_stars, stars, stars),
                    systemName = if (stars == 0) "star" else "star.fill",
                    showDisclosure = false,
                    trailing = if (selectedStars == stars) ({ SfIcon("checkmark", null) }) else null,
                    onClick = { onSelect(stars * RatingPointsPerStar) },
                )
            }
        }
    }
}
