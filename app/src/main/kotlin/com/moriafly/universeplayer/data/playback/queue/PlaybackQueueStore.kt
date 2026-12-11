package com.moriafly.universeplayer.data.playback.queue

import android.content.SharedPreferences
import com.moriafly.universeplayer.data.library.Song
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class NamedPlaybackQueue(val id: UUID, val name: String)

internal data class PlaybackQueueCatalog(
    val activeId: UUID? = null,
    val named: List<NamedPlaybackQueue> = emptyList(),
) {
    fun contains(id: UUID?): Boolean = id == null || named.any { it.id == id }
}

internal data class StoredQueueTrack(val key: Long, val songId: UUID, val fromAutoplay: Boolean = false)

internal data class StoredPlaybackQueue(
    val entries: List<StoredQueueTrack> = emptyList(),
    val originalOrder: List<Long> = emptyList(),
    val selectedKey: Long = -1,
    val repeat: RepeatMode = RepeatMode.OFF,
    val shuffled: Boolean = false,
    val positionMillis: Long = 0,
    val wasPlaying: Boolean = false,
    val loopAll: Boolean = repeat == RepeatMode.ALL,
) {
    fun withAppendedSong(song: Song): StoredPlaybackQueue {
        val key = (entries.maxOfOrNull(StoredQueueTrack::key) ?: 0) + 1
        return copy(
            entries = entries + StoredQueueTrack(key, song.id),
            originalOrder = originalOrder + key,
            selectedKey = if (entries.isEmpty()) key else selectedKey,
        )
    }

    fun resolve(songs: Map<UUID, Song>): ResolvedPlaybackQueue {
        val playable = entries.mapNotNull { entry ->
            songs[entry.songId]?.let { QueueEntry(entry.key, it, entry.fromAutoplay) }
        }
        val keys = playable.map(QueueEntry::key)
        val selected = playable.indexOfFirst { it.key == selectedKey }
        val index = if (playable.isEmpty()) -1 else selected.coerceAtLeast(0)
        val position = if (selected >= 0) {
            val duration = playable[selected].song.durationMillis
            positionMillis.coerceIn(0, if (duration > 0) duration - 1 else Long.MAX_VALUE)
        } else 0
        val order = originalOrder.filter(keys.toHashSet()::contains)
        return ResolvedPlaybackQueue(
            queue = PlaybackQueue(playable, index, repeat, shuffled, loopAll = loopAll),
            originalOrder = (order + keys).distinct(),
            positionMillis = position,
            wasPlaying = selected >= 0 && wasPlaying,
            missingCount = entries.size - playable.size,
        )
    }
}

internal data class ResolvedPlaybackQueue(
    val queue: PlaybackQueue,
    val originalOrder: List<Long>,
    val positionMillis: Long,
    val wasPlaying: Boolean,
    val missingCount: Int,
)

internal class PlaybackQueueStore(private val preferences: SharedPreferences) {
    fun readCatalog(): PlaybackQueueCatalog {
        val array = preferences.getString("named_queues", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
        val named = if (array == null) emptyList() else {
            (0 until array.length()).mapNotNull { index ->
                val row = array.optJSONObject(index) ?: return@mapNotNull null
                val id = parseUuid(row.optString("id")) ?: return@mapNotNull null
                val name = row.optString("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
                NamedPlaybackQueue(id, name)
            }.distinctBy(NamedPlaybackQueue::id)
        }
        val activeId = preferences.getString("active_named_queue", null)?.let(::parseUuid)
            ?.takeIf { id -> named.any { it.id == id } }
        return PlaybackQueueCatalog(activeId, named)
    }

    fun readActive(): StoredPlaybackQueue {
        val queue = decode(preferences.getString("queue", null))
        if (queue.selectedKey != preferences.getLong("progress_entry", -1)) return queue
        return queue.copy(
            positionMillis = preferences.getLong("progress_position", 0),
            wasPlaying = preferences.getBoolean("progress_playing", false),
        )
    }

    fun readInactive(id: UUID?): StoredPlaybackQueue =
        decode(preferences.getString(storageKey(id), null))

    fun saveInactive(id: UUID?, queue: StoredPlaybackQueue) {
        preferences.edit().putString(storageKey(id), encode(queue)).apply()
    }

    fun saveActive(queue: StoredPlaybackQueue, includeEntries: Boolean) {
        preferences.edit().writeActive(queue, includeEntries).apply()
    }

    fun saveCatalog(catalog: PlaybackQueueCatalog, deletedId: UUID? = null) {
        preferences.edit().writeCatalog(catalog).also { editor ->
            deletedId?.let { editor.remove(storageKey(it)) }
        }.apply()
    }

    fun switchActive(
        outgoingId: UUID?,
        outgoing: StoredPlaybackQueue,
        catalog: PlaybackQueueCatalog,
        incoming: StoredPlaybackQueue,
        deletedId: UUID? = null,
    ) {
        val editor = preferences.edit().writeCatalog(catalog).writeActive(incoming, includeEntries = true)
        if (deletedId == null || outgoingId != deletedId) {
            editor.putString(storageKey(outgoingId), encode(outgoing))
        }
        editor.remove(storageKey(catalog.activeId))
        if (deletedId != null) editor.remove(storageKey(deletedId))
        editor.apply()
    }

    private fun SharedPreferences.Editor.writeCatalog(catalog: PlaybackQueueCatalog): SharedPreferences.Editor =
        putString("named_queues", JSONArray(catalog.named.map { queue ->
            JSONObject().put("id", queue.id.toString()).put("name", queue.name)
        }).toString()).putString("active_named_queue", catalog.activeId?.toString())

    private fun SharedPreferences.Editor.writeActive(
        queue: StoredPlaybackQueue,
        includeEntries: Boolean,
    ): SharedPreferences.Editor {
        if (includeEntries) putString("queue", encode(queue))
        return putLong("progress_entry", queue.selectedKey)
            .putLong("progress_position", queue.positionMillis)
            .putBoolean("progress_playing", queue.wasPlaying)
    }

    private fun storageKey(id: UUID?): String =
        if (id == null) "inactive_session_queue" else "inactive_named_queue.$id"

    private fun encode(queue: StoredPlaybackQueue): String = JSONObject()
        .put("entries", JSONArray(queue.entries.map { row ->
            JSONObject().put("song", row.songId.toString()).put("key", row.key)
                .apply { if (row.fromAutoplay) put("autoplay", true) }
        }))
        .put("original", JSONArray(queue.originalOrder))
        .put("selected", queue.selectedKey)
        .put("shuffled", queue.shuffled)
        .put("repeat", queue.repeat.name)
        .put("loopAll", queue.loopAll)
        .put("position", queue.positionMillis)
        .put("playing", queue.wasPlaying)
        .toString()

    private fun decode(text: String?): StoredPlaybackQueue {
        val queue = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return StoredPlaybackQueue()
        val rows = queue.optJSONArray("entries") ?: return StoredPlaybackQueue()
        val entries = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = parseUuid(row.optString("song")) ?: return@mapNotNull null
            val key = row.optLong("key", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            StoredQueueTrack(key, id, row.optBoolean("autoplay"))
        }.distinctBy(StoredQueueTrack::key)
        val order = queue.optJSONArray("original")
        val original = if (order == null) entries.map(StoredQueueTrack::key) else List(order.length(), order::optLong)
        val repeat = RepeatMode.entries.firstOrNull { it.name == queue.optString("repeat") } ?: RepeatMode.OFF
        return StoredPlaybackQueue(
            entries = entries,
            originalOrder = original,
            selectedKey = queue.optLong("selected", -1),
            repeat = repeat,
            shuffled = queue.optBoolean("shuffled"),
            positionMillis = queue.optLong("position").coerceAtLeast(0),
            wasPlaying = queue.optBoolean("playing"),
            loopAll = queue.optBoolean("loopAll", repeat == RepeatMode.ALL),
        )
    }

    private fun parseUuid(value: String): UUID? = runCatching { UUID.fromString(value) }.getOrNull()
}
