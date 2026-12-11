package com.moriafly.universeplayer.data.library

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class ListeningRange(val from: Long, val until: Long, val zone: ZoneId) {
    constructor(first: LocalDate?, last: LocalDate?, zone: ZoneId) : this(
        first?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: 0L,
        last?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE,
        zone,
    )

    fun contains(time: Long?): Boolean = time != null && time >= from && time < until

    fun dateOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
}

internal data class ListeningReport(
    val listenedMillis: Long,
    val plays: Int,
    val completions: Int,
    val tracks: List<ListeningRank>,
    val artists: List<ListeningRank>,
    val albums: List<ListeningRank>,
    val days: List<ListeningDay>,
    val history: List<ListeningRecord>,
)

internal data class ListeningRecord(
    val id: UUID,
    val trackId: UUID,
    val title: String,
    val artist: String,
    val lastListenedAt: Long,
    val listenedMillis: Long,
)

internal data class ListeningRank(val id: UUID?, val title: String, val subtitle: String, val listenedMillis: Long)

internal data class ListeningDay(
    val date: LocalDate,
    val listenedMillis: Long = 0L,
    val plays: Int = 0,
    val completions: Int = 0,
)

internal fun buildListeningReport(
    range: ListeningRange,
    slices: List<ListeningSlice>,
    songs: List<Song>,
    credits: List<ListeningArtist>,
): ListeningReport {
    val catalog = songs.associateBy(Song::id)
    val artistsByTrack = credits.groupBy(ListeningArtist::trackId)
    val tracks = mutableMapOf<RankKey, Long>()
    val artists = mutableMapOf<RankKey, Long>()
    val albums = mutableMapOf<RankKey, Long>()
    val days = mutableMapOf<LocalDate, ListeningDay>()
    fun modifyDay(date: LocalDate, update: (ListeningDay) -> ListeningDay) {
        days[date] = update(days[date] ?: ListeningDay(date))
    }

    val history = slices.groupBy(ListeningSlice::sessionId).mapNotNull { (id, periods) ->
        val session = periods.first()
        val trackId = session.trackId
        val song = catalog[trackId]
        val title = song?.title ?: session.title
        val artist = song?.artist ?: session.artist
        val album = song?.album ?: session.album
        session.qualifiedAt?.takeIf(range::contains)?.let { qualifiedAt ->
            modifyDay(range.dateOf(qualifiedAt)) { it.copy(plays = it.plays + 1) }
        }
        session.completedAt?.takeIf(range::contains)?.let { completedAt ->
            modifyDay(range.dateOf(completedAt)) { it.copy(completions = it.completions + 1) }
        }
        var listened = 0L
        var lastListened = 0L
        for (span in periods) {
            var cursor = maxOf(range.from, span.startedAt)
            val end = minOf(range.until, span.endedAt)
            if (cursor >= end) continue
            listened += end - cursor
            lastListened = maxOf(lastListened, end - 1)
            while (cursor < end) {
                val date = range.dateOf(cursor)
                val midnight = date.plusDays(1).atStartOfDay(range.zone).toInstant().toEpochMilli()
                val next = minOf(end, midnight)
                modifyDay(date) { it.copy(listenedMillis = it.listenedMillis + next - cursor) }
                cursor = next
            }
        }
        if (listened == 0L) return@mapNotNull null
        tracks.credit(RankKey(trackId, title, artist), listened)
        val performers = artistsByTrack[trackId].orEmpty()
        if (performers.isNotEmpty()) {
            for (performer in performers) artists.credit(RankKey(performer.id, performer.name), listened)
        } else if (artist.isNotBlank()) {
            artists.credit(RankKey(null, artist), listened)
        }
        val albumId = song?.albumId ?: session.albumId
        if (album.isNotBlank()) albums.credit(RankKey(albumId, album, if (albumId == null) artist else ""), listened)
        ListeningRecord(id, trackId, title, artist, lastListened, listened)
    }
    return ListeningReport(
        listenedMillis = days.values.sumOf(ListeningDay::listenedMillis),
        plays = days.values.sumOf(ListeningDay::plays),
        completions = days.values.sumOf(ListeningDay::completions),
        tracks = tracks.ranked(),
        artists = artists.ranked(),
        albums = albums.ranked(),
        days = days.values.sortedByDescending(ListeningDay::date),
        history = history.sortedByDescending(ListeningRecord::lastListenedAt),
    )
}

private data class RankKey(val id: UUID?, val title: String, val subtitle: String = "")

private fun MutableMap<RankKey, Long>.credit(key: RankKey, millis: Long) {
    this[key] = getOrDefault(key, 0L) + millis
}

private fun Map<RankKey, Long>.ranked(): List<ListeningRank> = entries
    .sortedWith(compareByDescending<Map.Entry<RankKey, Long>> { it.value }.thenBy { it.key.title })
    .map { (key, millis) -> ListeningRank(key.id, key.title, key.subtitle, millis) }
