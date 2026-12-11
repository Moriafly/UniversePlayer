package com.moriafly.universeplayer.data.library

import java.text.Normalizer
import java.util.Locale
import java.util.UUID

private const val DurationToleranceMillis = 2_000L

internal data class DuplicateRemoval(
    val members: Set<UUID>,
    val kept: Set<UUID>,
    val preferred: UUID,
) {
    val removed = members - kept

    init {
        require(removed.isNotEmpty() && members.containsAll(kept) && preferred in kept)
    }
}

internal fun preferredDuplicate(songs: List<Song>, artwork: Set<UUID>): Song = songs.maxWith(
    compareBy<Song> { it.id in artwork }
        .thenBy(Song::bitRateBps)
        .thenBy(Song::isFavorite)
        .thenBy(Song::playCount)
        .thenByDescending(Song::addedAtEpochMillis)
        .thenByDescending(Song::id),
)

internal fun findPossibleDuplicates(songs: List<Song>): List<List<Song>> = songs.asSequence()
    .filter { song ->
        song.title.isNotBlank() && song.artist.isNotBlank() && song.durationMillis > 0 &&
            !song.uri.startsWith(UnavailableAudioPrefix)
    }
    .groupBy { it.title.duplicateKey() to it.artist.duplicateKey() }
    .values
    .flatMap { matchingTags ->
        val groups = mutableListOf<MutableList<Song>>()
        for (song in matchingTags.sortedWith(compareBy(Song::durationMillis, Song::id))) {
            val group = groups.lastOrNull()
            if (group != null && song.durationMillis - group.first().durationMillis <= DurationToleranceMillis) {
                group.add(song)
            } else {
                groups.add(mutableListOf(song))
            }
        }
        groups.filter { group -> group.any { it.uri != group.first().uri } }
    }
    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.first().title })

private fun String.duplicateKey(): String = Normalizer.normalize(trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)
