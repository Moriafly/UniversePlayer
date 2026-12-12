package com.moriafly.universeplayer.ui.screen.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.mediarouter.app.SystemOutputSwitcherDialogController
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.data.settings.PlayerBackgroundMode
import com.moriafly.universeplayer.data.settings.SpectrumStyle
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.player.lyrics.LyricsPane
import com.moriafly.universeplayer.ui.screen.player.queue.QueuePane
import com.moriafly.universeplayer.ui.screen.queuemanager.QueueManagerScreen
import com.moriafly.universeplayer.ui.screen.queuepicker.QueuePickerScreen
import com.moriafly.universeplayer.ui.screen.settings.SleepTimer
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.glassBackdropSource
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.trackBackdropPosition

internal enum class PlayerPanel { COVER, LYRICS, QUEUE }
private enum class PlayerTool { RATE, SLEEP, OUTPUT, SPECTRUM, ADD, QUEUES }

@Composable
internal fun PlayerScreen(
    song: Song,
    librarySongs: List<Song>,
    service: PlaybackService,
    viewModel: PlayerViewModel,
    preferences: LibraryPreferences,
    panel: PlayerPanel,
    onPanelChange: (PlayerPanel) -> Unit,
    onRateSong: (java.util.UUID) -> Unit,
    transition: PlayerExpansion,
    modifier: Modifier = Modifier,
) {
    val shell = GlasmioTheme.appearance
    val glass = rememberLayerBackdrop()
    val palette = if (preferences.playerBackground == PlayerBackgroundMode.THEME) GlasmioTheme.colors
    else defaultGlassColors(true, Color.White).copy(
        groupedBackground = Color(0xFF211B2F), secondaryContent = Color.White.copy(alpha = 0.55f),
    )
    val view = LocalView.current
    if (panel == PlayerPanel.LYRICS && preferences.keepLyricsAwake) {
        DisposableEffect(view) {
            val wasAwake = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = wasAwake }
        }
    }
    var tool by rememberSaveable { mutableStateOf<PlayerTool?>(null) }
    var focus by rememberSaveable(panel) { mutableStateOf(false) }
    val queue by service.queue.collectAsStateWithLifecycle()
    val waveform = if (preferences.waveformProgress) rememberPlayerWaveform(song, preferences.waveformHeight) else null
    val actions: @Composable (() -> Unit) -> Unit = { dismiss ->
        MenuAction(R.string.playback_rate, dismiss, "gauge.with.dots.needle.50percent") { tool = PlayerTool.RATE }
        MenuAction(R.string.sleep_timer, dismiss, "moon.zzz") { tool = PlayerTool.SLEEP }
        MenuAction(R.string.rate_song, dismiss, "star.leadinghalf.filled") { onRateSong(song.id) }
        MenuAction(R.string.playback_output_details, dismiss, "hifispeaker") { tool = PlayerTool.OUTPUT }
        MenuAction(R.string.spectrum_style, dismiss, "waveform") { tool = PlayerTool.SPECTRUM }
    }
    CompositionLocalProvider(
        LocalGlassColors provides palette,
        LocalPlayerMenuAppearance provides shell,
        LocalGlassAppearance provides shell.copy(reduceTransparency = true, liquidGlassEnabled = false),
        LocalBlurBackdrop provides glass,
    ) {
        Box(modifier.glassBackdropSource(glass).trackBackdropPosition(glass)) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = (transition.sheet.progress * 2f).coerceAtMost(1f) }) {
                PlayerBackdrop(song, service, preferences.playerBackground, preferences.playerBackgroundSpeed, transition.expanded)
            }
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val wide = maxWidth > maxHeight && maxWidth >= 560.dp
                val tight = wide || maxHeight < 650.dp
                val inset = if (tight) 18.dp else 26.dp
                val controls: @Composable () -> Unit = {
                    Column(
                        Modifier.fillMaxWidth().graphicsLayer { alpha = transition.reveal }.padding(horizontal = inset),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Transport(song, service, queue.current?.key, waveform, queue.sleepUntil, tight)
                        PanelActions(panel, onPanelChange, Modifier.padding(vertical = if (tight) 2.dp else 12.dp))
                    }
                }
                val options: @Composable () -> Unit = {
                    PlayerOptionsMenu(itemCount = 5, content = actions)
                }
                val detail: @Composable (PlayerPanel, @Composable () -> Unit) -> Unit = { page, thumbnail ->
                    val header: @Composable (@Composable () -> Unit) -> Unit = { menu ->
                        TrackHeading(song, transition, thumbnail, menu)
                    }
                    when (page) {
                        PlayerPanel.COVER -> Unit
                        PlayerPanel.LYRICS -> key(song.id) {
                            LyricsPane(
                                song = song, preferences = preferences, service = service,
                                focused = focus, onFocus = { focus = !focus },
                                favorite = { viewModel.toggleFavorite(song.id) },
                                playbackActions = actions, header = header,
                            )
                        }
                        PlayerPanel.QUEUE -> Column(Modifier.fillMaxSize()) {
                            val hasNext = queue.index + 1 < queue.entries.size
                            header {
                                PlayerOptionsMenu(if (hasNext) 9 else 8) { close ->
                                    MenuAction(R.string.add_songs_to_queue, close, "text.badge.plus") { tool = PlayerTool.ADD }
                                    MenuAction(R.string.playback_queues, close, "list.bullet.rectangle") { tool = PlayerTool.QUEUES }
                                    actions(close)
                                    FavoriteAction(song, close) { viewModel.toggleFavorite(song.id) }
                                    if (hasNext) MenuAction(R.string.clear_upcoming, close, "trash", true, service::clearUpcoming)
                                }
                            }
                            QueuePane(
                                queue, service, preferences.playback,
                                onChange = { viewModel.setPreferences(preferences.copy(playback = it)) },
                                onAdd = { tool = PlayerTool.ADD },
                                modifier = Modifier.weight(1f).graphicsLayer { alpha = transition.reveal },
                            )
                        }
                    }
                }
                if (wide && !focus) {
                    Row(
                        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            Modifier.weight(1f).widthIn(max = 500.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AlbumTile(
                                song, service, preferences, transition, panel,
                                onPanelChange, Modifier.weight(1f).fillMaxWidth(),
                            )
                            if (panel != PlayerPanel.COVER) controls()
                        }
                        Column(Modifier.weight(1f).widthIn(max = 560.dp).padding(top = 24.dp)) {
                            if (panel == PlayerPanel.COVER) {
                                TrackHeading(song, transition, favorite = { viewModel.toggleFavorite(song.id) }, menu = options)
                                controls()
                            } else {
                                detail(panel) {}
                            }
                        }
                    }
                } else {
                    Column(
                        Modifier.align(Alignment.Center).widthIn(max = 640.dp).fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        SharedTransitionLayout(Modifier.fillMaxWidth().weight(1f)) {
                            AnimatedContent(
                                targetState = panel,
                                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                                label = "Now playing panel",
                            ) { page ->
                                val shared = rememberSharedContentState(song.id)
                                val cover = Modifier.sharedElement(shared, this@AnimatedContent)
                                Column(
                                    Modifier.fillMaxSize().padding(horizontal = inset).padding(top = if (tight) 26.dp else 36.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    if (page == PlayerPanel.COVER) {
                                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            AlbumTile(song, service, preferences, transition, page, onPanelChange, cover)
                                        }
                                        TrackHeading(song, transition, favorite = { viewModel.toggleFavorite(song.id) }, menu = options)
                                    } else {
                                        detail(page) {
                                            Cover(
                                                song,
                                                cover.size(48.dp).coverTravel(transition)
                                                    .clickable(onClickLabel = stringResource(R.string.player_artwork)) {
                                                        onPanelChange(PlayerPanel.COVER)
                                                    },
                                                radius = 9.dp, pixels = 240, previewPixels = 144,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (!focus) controls()
                    }
                }
                Box(
                    Modifier.align(Alignment.TopCenter).width(112.dp).height(32.dp)
                        .graphicsLayer { alpha = transition.reveal }
                        .clickable(onClickLabel = stringResource(R.string.close)) { transition.sheet.collapseSoft() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(38.dp, 5.dp).background(palette.content.copy(alpha = 0.32f), CircleShape))
                }
            }
        }
        val close: () -> Unit = { tool = null }
        when (tool) {
            null -> Unit
            PlayerTool.ADD -> QueuePickerScreen(librarySongs, close) { tracks, next ->
                service.enqueue(tracks, next)
                close()
            }
            PlayerTool.QUEUES -> QueueManagerScreen(service, close)
            PlayerTool.OUTPUT -> PlaybackOutputDetails(service, song, viewModel, onDismiss = close)
            PlayerTool.SLEEP -> SleepTimer(close, service::setSleepTimer)
            PlayerTool.RATE -> PlaybackRateSheet(preferences.playback.rate, service, viewModel::setPlaybackRate, close)
            PlayerTool.SPECTRUM -> SpectrumStylePicker(preferences.spectrumStyle, close) { style ->
                viewModel.setPreferences(viewModel.preferences.value.copy(spectrumStyle = style))
            }
        }
    }
}

@Composable
private fun TrackHeading(
    song: Song,
    expansion: PlayerExpansion,
    leading: @Composable () -> Unit = {},
    menu: @Composable () -> Unit,
    favorite: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading()
        Row(
            Modifier.weight(1f).graphicsLayer { alpha = expansion.reveal },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val type = GlasmioTheme.typography.titleMedium
            Column(Modifier.weight(1f)) {
                PlayerText(song.title, style = type, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                PlayerText(
                    song.artist.ifBlank { stringResource(R.string.unknown_artist) },
                    color = GlasmioTheme.colors.secondaryContent, style = type, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (favorite != null) {
                PlayerIcon(
                    R.drawable.ic_heart, if (song.isFavorite) R.string.unfavorite else R.string.favorite, favorite,
                    systemName = if (song.isFavorite) "star.fill" else "star",
                )
            }
            menu()
        }
    }
}

@Composable
private fun AlbumTile(
    song: Song,
    service: PlaybackService,
    preferences: LibraryPreferences,
    expansion: PlayerExpansion,
    panel: PlayerPanel,
    show: (PlayerPanel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val player = service.state.collectAsStateWithLifecycle()
    val playing by remember(player) { derivedStateOf { player.value.phase == PlaybackPhase.PLAYING } }
    val zoom by animateFloatAsState(
        if (playing || panel != PlayerPanel.COVER) 1f else 0.82f,
        animationSpec = if (playing) spring(dampingRatio = 0.72f) else tween(360),
        label = "Playback artwork scale",
    )
    val target = if (panel == PlayerPanel.COVER) PlayerPanel.LYRICS else PlayerPanel.COVER
    val label = stringResource(if (target == PlayerPanel.LYRICS) R.string.lyrics else R.string.player_artwork)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier.widthIn(max = 500.dp).aspectRatio(1f).coverTravel(expansion)
                .graphicsLayer {
                    scaleX = 1f + (zoom - 1f) * expansion.sheet.progress
                    scaleY = scaleX
                    shape = RoundedCornerShape(18.dp)
                    clip = true
                    shadowElevation = 14.dp.toPx()
                }.clickable(onClickLabel = label) { show(target) },
        ) {
            Cover(song, Modifier.matchParentSize(), radius = 0.dp, pixels = 900, previewPixels = 144)
            if (expansion.expanded && panel == PlayerPanel.COVER && preferences.spectrumStyle != SpectrumStyle.OFF) {
                PlayerSpectrumOverlay(song, service, preferences.spectrumStyle, preferences.spectrumColor, Modifier.matchParentSize())
            }
        }
    }
}

@Composable
private fun PanelActions(panel: PlayerPanel, show: (PlayerPanel) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(
        modifier.fillMaxWidth().height(48.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelButton(panel, PlayerPanel.LYRICS, R.drawable.ic_lyrics, R.string.lyrics, show)
        PlayerIcon(R.drawable.ic_disc, R.string.player_audio_output, { chooseOutput(context) }, systemName = "airplay.audio")
        PanelButton(panel, PlayerPanel.QUEUE, R.drawable.ic_queue, R.string.queue, show)
    }
}

@Composable
private fun PanelButton(panel: PlayerPanel, target: PlayerPanel, icon: Int, label: Int, show: (PlayerPanel) -> Unit) {
    val current = panel == target
    val shade = if (current) GlasmioTheme.colors.content.copy(alpha = 0.18f) else Color.Transparent
    PlayerIcon(
        icon, label, { show(if (current) PlayerPanel.COVER else target) },
        Modifier.background(shade, RoundedCornerShape(12.dp)).semantics { selected = current },
        size = 40.dp,
    )
}

private fun chooseOutput(context: Context) {
    if (!SystemOutputSwitcherDialogController.showDialog(context)) {
        try {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.player_audio_output_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
}
