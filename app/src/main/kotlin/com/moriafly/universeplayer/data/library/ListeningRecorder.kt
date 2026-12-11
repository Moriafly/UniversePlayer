package com.moriafly.universeplayer.data.library

import com.moriafly.universeplayer.data.entity.ListeningSession
import com.moriafly.universeplayer.data.entity.ListeningSpan
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.playback.PlaybackState
import java.util.UUID
import kotlin.math.abs

/** Turns audio-output checkpoints into spans that can be clipped to a calendar range. */
internal class ListeningRecorder(
    private val now: () -> Long = System::currentTimeMillis,
    private val save: (ListeningSession, ListeningSpan?) -> Unit,
) {
    private var session: ListeningSession? = null
    private var span: ListeningSpan? = null
    private var outputMillis = 0L
    private var savedOutputMillis = 0L
    private var mediaMillis = 0.0
    private var trackDuration = 0L
    private var trackStart = 0L
    private var canComplete = false
    private var dirty = false

    fun start(song: Song, positionMillis: Long, state: PlaybackState) {
        session = ListeningSession(UUID.randomUUID(), song.id, song.title, song.artist, song.album, song.albumId)
        span = null
        outputMillis = state.renderedAudioMillis
        savedOutputMillis = outputMillis
        mediaMillis = 0.0
        trackDuration = song.durationMillis
        trackStart = song.startPositionMillis
        canComplete = positionMillis <= SeekToleranceMillis
    }

    fun observe(state: PlaybackState) {
        val current = session ?: return
        val listened = state.renderedAudioMillis - outputMillis
        if (listened > 0) {
            val ending = now()
            val active = span
            span = if (active != null && abs(active.endedAt + listened - ending) <= ClockToleranceMillis) {
                active.copy(endedAt = active.endedAt + listened)
            } else {
                flush()
                ListeningSpan(UUID.randomUUID(), current.id, ending - listened, ending)
            }
            outputMillis = state.renderedAudioMillis
            mediaMillis += listened * state.playbackSpeed.toDouble()
            if (trackDuration <= 0) trackDuration = (state.durationMillis - trackStart).coerceAtLeast(0L)
            val threshold = if (trackDuration > 0) minOf(30_000L, trackDuration / 2) else 30_000L
            if (current.qualifiedAt == null && mediaMillis >= threshold) {
                session = current.copy(qualifiedAt = ending)
            }
            dirty = true
            if (outputMillis - savedOutputMillis >= CheckpointMillis) flush()
        }
        if (state.phase != PlaybackPhase.PLAYING) endSpan()
    }

    fun interrupt(state: PlaybackState, seekForwardMillis: Long = 0L) {
        observe(state)
        endSpan()
        if (seekForwardMillis > SeekToleranceMillis) canComplete = false
    }

    fun finish(state: PlaybackState, natural: Boolean = false) {
        observe(state)
        val current = session
        if (current != null && natural && canComplete && mediaMillis > 0 &&
            (current.qualifiedAt != null || trackDuration <= 0)
        ) {
            val endedAt = now()
            session = current.copy(qualifiedAt = current.qualifiedAt ?: endedAt, completedAt = endedAt)
            dirty = true
        }
        endSpan()
        session = null
    }

    fun flush() {
        val current = session ?: return
        if (!dirty) return
        save(current, span)
        dirty = false
        savedOutputMillis = outputMillis
    }

    private fun endSpan() {
        flush()
        span = null
    }

    private companion object {
        const val CheckpointMillis = 4_000L
        const val ClockToleranceMillis = 500L
        const val SeekToleranceMillis = 750L
    }
}
