package com.moriafly.universeplayer.data.library

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.moriafly.universeplayer.data.entity.ListeningSession
import com.moriafly.universeplayer.data.entity.ListeningSpan
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Dao
internal abstract class ListeningHistoryDao {
    @Upsert
    protected abstract suspend fun saveSession(session: ListeningSession)

    @Upsert
    protected abstract suspend fun saveSpan(span: ListeningSpan)

    @Transaction
    open suspend fun save(session: ListeningSession, span: ListeningSpan?) {
        saveSession(session)
        if (span != null) saveSpan(span)
    }

    @Query(
        """
        SELECT span.sessionId, COALESCE(redirect.trackId, session.trackId) AS trackId,
            session.title, session.artist, session.album, session.albumId,
            session.qualifiedAt, session.completedAt, span.startedAt, span.endedAt
        FROM listening_spans AS span
        JOIN listening_sessions AS session ON session.id = span.sessionId
        LEFT JOIN track_redirects AS redirect ON redirect.oldTrackId = session.trackId
        WHERE (span.endedAt > :from AND span.startedAt < :until)
            OR (session.qualifiedAt >= :from AND session.qualifiedAt < :until)
            OR (session.completedAt >= :from AND session.completedAt < :until)
        ORDER BY span.endedAt DESC
        """,
    )
    abstract fun observe(from: Long, until: Long): Flow<List<ListeningSlice>>

    @Query(
        """
        SELECT DISTINCT credit.trackId, artist.id, artist.name
        FROM track_artists AS credit
        JOIN artists AS artist ON artist.id = credit.artistId
        WHERE credit.role IN ('PRIMARY', 'FEATURED', 'PERFORMER')
        """,
    )
    abstract fun observeArtists(): Flow<List<ListeningArtist>>
}

internal data class ListeningArtist(val trackId: UUID, val id: UUID, val name: String)

internal data class ListeningSlice(
    val sessionId: UUID,
    val trackId: UUID,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: UUID?,
    val qualifiedAt: Long?,
    val completedAt: Long?,
    val startedAt: Long,
    val endedAt: Long,
)
