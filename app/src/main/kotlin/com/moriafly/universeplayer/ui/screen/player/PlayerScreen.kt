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
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.mediarouter.app.SystemOutputSwitcherDialogController
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.artwork.cachedArtwork
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.data.settings.PlayerBackgroundMode
import com.moriafly.universeplayer.data.settings.SpectrumStyle
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.player.lyrics.LyricsPane
import com.moriafly.universeplayer.ui.screen.player.queue.QueuePane
import com.moriafly.universeplayer.ui.screen.queuemanager.QueueManagerScreen
import com.moriafly.universeplayer.ui.screen.queuepicker.QueuePickerScreen
import com.moriafly.universeplayer.ui.screen.settings.SleepTimer
import io.github.neoruaa.glasmio.core.GlassColors
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.glassBackdropSource
import io.github.neoruaa.glasmio.glass.render.backdrops.LayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.icons.LocalGlasmioIconTint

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
    val outerColors = GlasmioTheme.colors
    val glass = rememberLayerBackdrop()
    val palette = if (preferences.playerBackground == PlayerBackgroundMode.THEME) outerColors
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
        LocalGlasmioIconTint provides { palette.content },
        LocalPlayerMenuAppearance provides shell,
        LocalGlassAppearance provides shell.copy(reduceTransparency = true, liquidGlassEnabled = false),
        LocalBlurBackdrop provides glass,
    ) {
        // Defer full-screen backdrop layer capture until settled to avoid double-rendering mid-transition.
        PlayerBackdropCapture(transition, glass, modifier) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = transition.backdropAlpha }) {
                PlayerBackdrop(song, service, preferences.playerBackground, preferences.playerBackgroundSpeed, transition)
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
                        TrackHeading(
                            song = song,
                            expansion = transition,
                            outerColors = outerColors,
                            besideCover = true,
                            leading = thumbnail,
                            menu = menu,
                        )
                    }
                    when (page) {
                        PlayerPanel.COVER -> Unit
                        PlayerPanel.LYRICS -> key(song.id) {
                            LyricsPane(
                                song = song, preferences = preferences, service = service,
                                focused = focus, onFocus = { focus = !focus },
                                favorite = { viewModel.toggleFavorite(song.id) },
                                playbackActions = actions, header = header, contentAlpha = { transition.reveal },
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
                                onPanelChange, arc = false, modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                            if (panel != PlayerPanel.COVER) controls()
                        }
                        Column(Modifier.weight(1f).widthIn(max = 560.dp).padding(top = 24.dp)) {
                            if (panel == PlayerPanel.COVER) {
                                TrackHeading(
                                    song = song,
                                    expansion = transition,
                                    outerColors = outerColors,
                                    besideCover = true,
                                    favorite = { viewModel.toggleFavorite(song.id) },
                                    menu = options,
                                )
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
                                    Modifier.fillMaxSize().padding(horizontal = inset).padding(top = if (tight) 20.dp else 22.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    if (page == PlayerPanel.COVER) {
                                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            AlbumTile(song, service, preferences, transition, page, onPanelChange, arc = true, modifier = cover)
                                        }
                                        TrackHeading(
                                            song = song,
                                            expansion = transition,
                                            outerColors = outerColors,
                                            besideCover = false,
                                            favorite = { viewModel.toggleFavorite(song.id) },
                                            menu = options,
                                        )
                                    } else {
                                        detail(page) {
                                            Box(
                                                cover.size(48.dp).coverTravel(transition, radius = 9.dp)
                                                    .clickable(onClickLabel = stringResource(R.string.player_artwork)) {
                                                        onPanelChange(PlayerPanel.COVER)
                                                    },
                                            ) {
                                                Cover(song, Modifier.matchParentSize(), radius = 9.dp, pixels = 240, previewPixels = 144)
                                                AnimatedArtwork(Modifier.matchParentSize())
                                            }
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
                        .clickable(onClickLabel = stringResource(R.string.close)) { transition.collapse() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(56.dp, 4.dp).background(palette.content.copy(alpha = 0.45f), CircleShape))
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
    outerColors: GlassColors,
    besideCover: Boolean,
    leading: @Composable () -> Unit = {},
    menu: @Composable () -> Unit,
    favorite: (() -> Unit)? = null,
) {
    val colors = GlasmioTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading()
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val type = GlasmioTheme.typography.titleMedium
            val fullSizeSp = type.fontSize.value.takeIf { it > 0f } ?: 16f
            val titleStyle = playerHeadingStyle(type, fullSizeSp, bold = true)
            val artistStyle = playerHeadingStyle(type, fullSizeSp, bold = false)
            val titleScale = MiniTitleFontSizeSp / fullSizeSp
            val artistScale = MiniArtistFontSizeSp / fullSizeSp
            var titleMetrics by remember(song.title) { mutableStateOf(HeadingMetrics()) }
            var artistMetrics by remember(song.artist) { mutableStateOf(HeadingMetrics()) }
            Column(Modifier.weight(1f)) {
                BasicText(
                    text = song.title,
                    modifier = Modifier.headingTravel(
                        expansion = expansion,
                        isArtist = false,
                        besideCover = besideCover,
                        fontScale = titleScale,
                        destinationMetrics = { titleMetrics },
                    ),
                    style = titleStyle,
                    color = { lerp(outerColors.content, colors.content, expansion.headingColorProgress) },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { titleMetrics = it.toHeadingMetrics() },
                )
                BasicText(
                    text = song.artist.ifBlank { stringResource(R.string.unknown_artist) },
                    modifier = Modifier.headingTravel(
                        expansion = expansion,
                        isArtist = true,
                        besideCover = besideCover,
                        fontScale = artistScale,
                        destinationMetrics = { artistMetrics },
                    ),
                    style = artistStyle,
                    color = { lerp(outerColors.secondaryContent, colors.secondaryContent, expansion.headingColorProgress) },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { artistMetrics = it.toHeadingMetrics() },
                )
            }
            Row(
                modifier = Modifier.graphicsLayer {
                    val r = expansion.reveal
                    alpha = r
                    val s = lerpFloat(0.88f, 1f, r)
                    scaleX = s
                    scaleY = s
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
}

@Composable
private fun AlbumTile(
    song: Song,
    service: PlaybackService,
    preferences: LibraryPreferences,
    expansion: PlayerExpansion,
    panel: PlayerPanel,
    show: (PlayerPanel) -> Unit,
    arc: Boolean,
    modifier: Modifier = Modifier,
) {
    val player = service.state.collectAsStateWithLifecycle()
    val playing by remember(player) { derivedStateOf { player.value.phase == PlaybackPhase.PLAYING } }
    val zoom by animateFloatAsState(
        if (playing || panel != PlayerPanel.COVER) 1f else 0.75f,
        animationSpec = if (playing) spring(dampingRatio = 0.72f) else tween(360),
        label = "Playback artwork scale",
    )
    val target = if (panel == PlayerPanel.COVER) PlayerPanel.LYRICS else PlayerPanel.COVER
    val label = stringResource(if (target == PlayerPanel.LYRICS) R.string.lyrics else R.string.player_artwork)
    Box(modifier, contentAlignment = Alignment.Center) {
        CoverShadowLayer(
            expansion = expansion,
            radius = 12.dp,
            elevation = 14.dp,
            modifier = Modifier.widthIn(max = 500.dp).aspectRatio(1f),
            arc = arc,
            zoom = { zoom },
        )
        Box(
            Modifier.widthIn(max = 500.dp).aspectRatio(1f)
                .coverTravel(expansion, radius = 12.dp, arc = arc) { zoom }
                .clickable(onClickLabel = label) { show(target) },
        ) {
            AlbumTileArtwork(song, service, preferences, expansion, panel, Modifier.matchParentSize())
        }
    }
}

@Composable
private fun AlbumTileArtwork(
    song: Song,
    service: PlaybackService,
    preferences: LibraryPreferences,
    expansion: PlayerExpansion,
    panel: PlayerPanel,
    modifier: Modifier = Modifier,
) {
    val expanded = expansion.expanded
    val coverPixels = if (expanded || cachedArtwork(song, 900) != null) 900 else 144
    Box(modifier) {
        Cover(song, Modifier.matchParentSize(), radius = 0.dp, pixels = coverPixels, previewPixels = 144)
        AnimatedArtwork(Modifier.matchParentSize())
        if (expanded && panel == PlayerPanel.COVER && preferences.spectrumStyle != SpectrumStyle.OFF) {
            PlayerSpectrumOverlay(song, service, preferences.spectrumStyle, preferences.spectrumColor, Modifier.matchParentSize())
        }
    }
}

@Composable
private fun PlayerBackdropCapture(
    transition: PlayerExpansion,
    glass: LayerBackdrop,
    modifier: Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val capture = if (transition.expanded) {
        Modifier.glassBackdropSource(glass).trackBackdropPosition(glass)
    } else {
        Modifier
    }
    Box(modifier.then(capture), content = content)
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
