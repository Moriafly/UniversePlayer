package com.moriafly.universeplayer.data.playback

import android.content.SharedPreferences
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.MeasuredReplayGain
import com.moriafly.universeplayer.playback.ReplayGainAdjustment
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

internal class ReplayGainCatalog(private val preferences: SharedPreferences) {
    private var albums = emptyMap<UUID?, List<Song>>()
    private val albumStamps = mutableMapOf<UUID, String>()

    fun updateLibrary(songs: List<Song>) {
        albums = songs.groupBy(Song::albumId)
        albumStamps.clear()
    }

    fun adjustment(song: Song): MeasuredReplayGain? {
        val track = preferences.getString("track:${song.id}", null)?.adjustment { song.replayGainStamp() }
        val album = song.albumId?.let { id ->
            val members = albums[id] ?: return@let null
            preferences.getString("album:$id", null)?.adjustment {
                albumStamps.getOrPut(id) { members.replayGainAlbumStamp() }
            }
        }
        return if (track != null || album != null) MeasuredReplayGain(track, album) else null
    }

    fun saveTrack(song: Song, adjustment: ReplayGainAdjustment) {
        preferences.edit().putTrack(song, adjustment).publish()
    }

    fun retainAfterTagWrites(original: List<Song>, refreshed: Map<UUID, Song>) {
        if (refreshed.isEmpty()) return
        val edits = preferences.edit()
        for ((albumId, members) in original.groupBy(Song::albumId)) {
            for (source in members) {
                val updated = refreshed[source.id] ?: continue
                edits.moveStamp("track:${source.id}", source.replayGainStamp(), updated.replayGainStamp())
            }
            if (albumId != null && members.any { it.id in refreshed }) {
                val current = members.map { refreshed[it.id] ?: it }
                if (current.all { it.albumId == albumId }) {
                    edits.moveStamp("album:$albumId", members.replayGainAlbumStamp(), current.replayGainAlbumStamp())
                }
            }
        }
        edits.apply()
    }

    private fun SharedPreferences.Editor.moveStamp(key: String, previous: String, updated: String) {
        val value = preferences.getString(key, null) ?: return
        if (value.substringBefore('|') == previous) {
            putString(key, updated + "|" + value.substringAfter('|'))
        }
    }

    private fun String.adjustment(stamp: () -> String): ReplayGainAdjustment? {
        val fields = split('|', limit = 3)
        if (fields.size != 3 || fields[0] != stamp()) return null
        val gain = fields[1].toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null
        val peak = fields[2].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
        return ReplayGainAdjustment(gain, peak)
    }

    class Scan(private val preferences: SharedPreferences) {
        private val edits = preferences.edit().clear()

        fun track(song: Song, adjustment: ReplayGainAdjustment) =
            edits.putTrack(song, adjustment)

        fun album(id: UUID, members: List<Song>, adjustment: ReplayGainAdjustment) =
            edits.putAdjustment("album:$id", members.replayGainAlbumStamp(), adjustment)

        fun publish() = edits.publish()
    }
}

private fun SharedPreferences.Editor.putTrack(song: Song, adjustment: ReplayGainAdjustment): SharedPreferences.Editor =
    putAdjustment("track:${song.id}", song.replayGainStamp(), adjustment)

private fun SharedPreferences.Editor.putAdjustment(
    key: String,
    stamp: String,
    adjustment: ReplayGainAdjustment,
): SharedPreferences.Editor = putString(key, "$stamp|${adjustment.gainDb}|${adjustment.peak ?: ""}")

private fun SharedPreferences.Editor.publish() {
    if (!commit()) throw IOException("Unable to save ReplayGain results")
}

private fun Song.replayGainStamp(): String {
    // Version the saved gains independently of the transient analysis cache.
    return waveformSource().cacheKey(1)
}

private fun List<Song>.replayGainAlbumStamp(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (member in sortedBy(Song::id)) {
        digest.update(member.id.toString().toByteArray(Charsets.UTF_8))
        digest.update(member.replayGainStamp().toByteArray(Charsets.UTF_8))
    }
    return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
