package com.moriafly.universeplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import android.util.SizeF
import android.widget.RemoteViews
import androidx.core.graphics.scale
import com.moriafly.universeplayer.MainActivity
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.artwork.loadArtwork
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueueStore
import com.moriafly.universeplayer.player.PlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlaybackWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                PlaybackWidgets.update(context, manager, ids)
            } finally {
                pending.finish()
            }
        }
    }
}

internal enum class PlaybackWidgetAction(val intentAction: String) {
    PREVIOUS("widget.playback.previous"),
    TOGGLE("widget.playback.toggle"),
    NEXT("widget.playback.next"),
    ;

    fun pendingIntent(context: Context): PendingIntent = PendingIntent.getForegroundService(
        context, 0, Intent(context, PlaybackService::class.java).setAction(intentAction), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        fun fromIntent(action: String?): PlaybackWidgetAction? = entries.firstOrNull { it.intentAction == action }
    }
}

internal object PlaybackWidgets {
    private const val ArtworkPixels = 200
    private var live: WidgetState? = null

    fun publish(context: Context, song: Song?, canPause: Boolean, artwork: Bitmap?) {
        val state = WidgetState(song?.title, song?.artist.orEmpty(), canPause, artwork)
        if (state == live) return
        live = state
        updateInstalled(context, state)
    }

    fun release(context: Context) {
        val state = live
        live = null
        if (state?.canPause == true) updateInstalled(context, state.copy(canPause = false))
    }

    suspend fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val state = live ?: recoverState(context)
        manager.updateAppWidget(ids, (live ?: state).views(context))
    }

    private fun updateInstalled(context: Context, state: WidgetState) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, PlaybackWidgetProvider::class.java))
        if (ids.isNotEmpty()) manager.updateAppWidget(ids, state.views(context))
    }

    private suspend fun recoverState(context: Context): WidgetState = withContext(Dispatchers.IO) {
        try {
            val queue = PlaybackQueueStore(PlayerStorage.active(context).preferences("playback")).readActive()
            val selected = queue.entries.firstOrNull { it.key == queue.selectedKey } ?: queue.entries.firstOrNull()
            val song = selected?.let { MusicLibraryRepository(PlayerDatabase.getInstance(context)).getSong(it.songId) }
            if (song == null) WidgetState() else WidgetState(
                title = song.title,
                artist = song.artist,
                artwork = loadArtwork(context, song, ArtworkPixels),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("UniversePlayer", "Unable to load the playback widget", error)
            WidgetState()
        }
    }

    private data class WidgetState(
        val title: String? = null,
        val artist: String = "",
        val canPause: Boolean = false,
        val artwork: Bitmap? = null,
    ) {
        fun views(context: Context): RemoteViews {
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val hasSong = title != null
            val previous = if (hasSong) PlaybackWidgetAction.PREVIOUS.pendingIntent(context) else null
            val toggle = if (hasSong) PlaybackWidgetAction.TOGGLE.pendingIntent(context) else open
            val next = if (hasSong) PlaybackWidgetAction.NEXT.pendingIntent(context) else null
            val thumbnail = artwork?.let { image ->
                val longest = maxOf(image.width, image.height)
                if (longest <= ArtworkPixels) image else image.scale(
                    (image.width.toLong() * ArtworkPixels / longest).toInt().coerceAtLeast(1),
                    (image.height.toLong() * ArtworkPixels / longest).toInt().coerceAtLeast(1),
                )
            }
            fun configured(layout: Int) = RemoteViews(context.packageName, layout).apply {
                setOnClickPendingIntent(R.id.widget_root, open)
                if (layout != R.layout.playback_widget_mini) {
                    setTextViewText(R.id.widget_title, title ?: context.getString(R.string.widget_choose_music))
                    setTextViewText(R.id.widget_artist, artist.ifBlank {
                        if (hasSong) context.getString(R.string.unknown_artist) else ""
                    })
                    if (thumbnail == null) {
                        setImageViewResource(R.id.widget_artwork, R.drawable.playback_widget_placeholder)
                    } else {
                        setImageViewBitmap(R.id.widget_artwork, thumbnail)
                    }
                }
                setOnClickPendingIntent(R.id.widget_previous, previous)
                setOnClickPendingIntent(R.id.widget_play, toggle)
                setOnClickPendingIntent(R.id.widget_next, next)
                setBoolean(R.id.widget_previous, "setEnabled", hasSong)
                setBoolean(R.id.widget_next, "setEnabled", hasSong)
                setInt(R.id.widget_previous, "setImageAlpha", if (hasSong) 255 else 102)
                setInt(R.id.widget_next, "setImageAlpha", if (hasSong) 255 else 102)
                setImageViewResource(R.id.widget_play, if (canPause) R.drawable.ic_pause else R.drawable.ic_play)
                setContentDescription(R.id.widget_play, context.getString(when {
                    !hasSong -> R.string.widget_choose_music
                    canPause -> R.string.pause
                    else -> R.string.play
                }))
            }
            return RemoteViews(
                mapOf(
                    SizeF(144f, 48f) to configured(R.layout.playback_widget_mini),
                    SizeF(220f, 90f) to configured(R.layout.playback_widget_compact),
                    SizeF(220f, 180f) to configured(R.layout.playback_widget_full),
                ),
            )
        }
    }
}
