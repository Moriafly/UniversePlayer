package com.moriafly.universeplayer.ui.screen.player.lyrics

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.lyrics.playbackLyricDelay
import com.moriafly.universeplayer.data.lyrics.playbackLyrics
import com.moriafly.universeplayer.data.lyrics.readLyricsDisplayPreferences
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.LyricTimeline
import com.moriafly.universeplayer.lyrics.parseLyrics
import com.moriafly.universeplayer.ui.component.PlayerText
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class LyricsOverlay(
    private val context: Context,
    private val library: MusicLibraryRepository,
    private val scope: CoroutineScope,
) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val preferences = PlayerStorage.active(context).preferences("library_preferences")
    private var view: ComposeView? = null
    private var owner: OverlayLifecycle? = null
    private val content = mutableStateOf(OverlayLyrics())
    private var trackId: UUID? = null
    private var lines = emptyList<LyricLine>()
    private var timeline = LyricTimeline(lines)
    private var load: Job? = null
    private var position = 0L
    private var delayMillis = 0L
    private var activeIndex = -1
    private var lyricsDisplay = preferences.readLyricsDisplayPreferences()

    fun update(id: UUID?, positionMillis: Long) {
        if (id == null || !preferences.getBoolean("lyrics_overlay", false) || !Settings.canDrawOverlays(context)) {
            reset()
            return
        }
        position = positionMillis
        if (trackId != id) {
            reset()
            lyricsDisplay = preferences.readLyricsDisplayPreferences()
            trackId = id
            load = scope.launch {
                val source = playbackLyrics(preferences, library, id)
                delayMillis = playbackLyricDelay(preferences, library, id)
                lines = withContext(Dispatchers.Default) { parseLyrics(source).filter { it.timeMillis >= 0 } }
                timeline = LyricTimeline(lines)
                render()
            }
        }
        render()
    }

    fun reset() {
        load?.cancel()
        load = null
        trackId = null
        activeIndex = -1
        lines = emptyList()
        timeline = LyricTimeline(lines)
        hide()
    }

    private fun hide() {
        view?.let(manager::removeViewImmediate)
        view = null
        owner?.close()
        owner = null
    }

    private fun render() {
        val index = timeline.activeIndex(position, delayMillis)
        val active = lines.getOrNull(index)
        if (active == null || active.text.isBlank()) {
            hide()
            return
        }
        if (index != activeIndex || view == null) {
            activeIndex = index
            val translation = if (lyricsDisplay.floatingTranslations) {
                active.companions.firstOrNull { it.kind == LyricCompanionKind.TRANSLATION }?.text
            } else null
            val next = if (lyricsDisplay.floatingNextLine) lines.getOrNull(index + 1)?.text else null
            content.value = OverlayLyrics(active.text, translation, next)
        }
        if (view != null) return
        val density = context.resources.displayMetrics.density
        val maxWidth = (context.resources.displayMetrics.widthPixels * 0.88f / density).dp
        val lifecycle = OverlayLifecycle()
        val overlay = ComposeView(context).apply {
            setViewTreeLifecycleOwner(lifecycle)
            setViewTreeSavedStateRegistryOwner(lifecycle)
            setContent {
                GlasmioTheme(isDark = true) {
                    GlasmioBackdropProvider(emptyBackdrop()) {
                        GlassSurface(sampleBackdrop = false) {
                            val lyrics = content.value
                            Column(Modifier.widthIn(max = maxWidth).padding(horizontal = 18.dp, vertical = 9.dp)) {
                                PlayerText(
                                    lyrics.current,
                                    style = GlasmioTheme.typography.bodyLarge.copy(fontSize = lyricsDisplay.floatingSize.sp),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val small = GlasmioTheme.typography.bodySmall.copy(fontSize = (lyricsDisplay.floatingSize - 2).sp)
                                lyrics.translation?.let {
                                    PlayerText(it, style = small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                lyrics.next?.takeIf(String::isNotBlank)?.let {
                                    PlayerText(it, color = GlasmioTheme.colors.secondaryContent, style = small,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (70 * density).toInt()
            alpha = 0.8f
        }
        try {
            manager.addView(overlay, layout)
            view = overlay
            owner = lifecycle
        } catch (_: SecurityException) {
            // The permission can be revoked while a track is playing.
            lifecycle.close()
        } catch (_: WindowManager.BadTokenException) {
            // The window manager can reject the overlay as a display is being removed.
            lifecycle.close()
        }
    }

    private class OverlayLifecycle : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry

        init {
            controller.performAttach()
            controller.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun close() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}

private data class OverlayLyrics(
    val current: String = "",
    val translation: String? = null,
    val next: String? = null,
)
