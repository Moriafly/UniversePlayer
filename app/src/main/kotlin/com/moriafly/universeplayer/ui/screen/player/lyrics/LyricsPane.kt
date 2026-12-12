package com.moriafly.universeplayer.ui.screen.player.lyrics

import android.text.TextDirectionHeuristics
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.KaraokeLineText
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.SyncedLineText
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.lyrics.LYRIC_DELAY_STEP_MILLIS
import com.moriafly.universeplayer.data.lyrics.MAX_LYRIC_DELAY_MILLIS
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.parseLyrics
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.DialogOption
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import com.moriafly.universeplayer.ui.screen.lyricseditor.LyricsViewModel
import com.moriafly.universeplayer.ui.screen.player.FavoriteAction
import com.moriafly.universeplayer.ui.screen.player.PlayerOptionsMenu
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Composable
internal fun LyricsPane(
    song: Song,
    preferences: LibraryPreferences,
    service: PlaybackService,
    focused: Boolean,
    onFocus: () -> Unit,
    favorite: () -> Unit,
    playbackActions: @Composable (() -> Unit) -> Unit,
    header: @Composable (@Composable () -> Unit) -> Unit,
    viewModel: LyricsViewModel = viewModel(),
) {
    val documents = LocalPlayerDocuments.current
    val revisions by viewModel.lyricsRevision.collectAsStateWithLifecycle()
    var lines by remember { mutableStateOf<List<LyricLine>?>(null) }
    var delayMillis by remember { mutableStateOf<Long?>(null) }
    var timing by remember { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(song.id, revisions[song.id], song.artworkRevision) {
        val raw = viewModel.loadLyrics(song.id)
        delayMillis = viewModel.loadLyricDelay(song.id)
        lines = withContext(Dispatchers.Default) { parseLyrics(raw) }
    }
    val current = lines
    val timed = remember(current) { current?.any { it.timeMillis >= 0 } == true }
    val edit = { viewModel.openLyricsEditor(song) }
    val attach = { documents.chooseLyrics(song.id) }
    val available = !current.isNullOrEmpty()
    Column(Modifier.fillMaxSize()) {
        header {
            val count = 7 + (if (available) 2 else if (focused) 1 else 0) + (if (timed) 2 else 0)
            PlayerOptionsMenu(count, R.string.lyrics_options) { dismiss ->
                if (available || focused) {
                    MenuAction(
                        if (focused) R.string.lyrics_show_controls else R.string.lyrics_focus,
                        dismiss, if (focused) "arrow.down.right.and.arrow.up.left" else "arrow.up.left.and.arrow.down.right",
                        action = onFocus,
                    )
                }
                if (timed) {
                    MenuAction(
                        if (follow) R.string.pause_following_lyrics else R.string.follow_lyrics,
                        dismiss, if (follow) "pause.circle" else "play.circle",
                    ) { follow = !follow }
                    MenuAction(R.string.lyric_timing, dismiss, "timer") { timing = true }
                }
                MenuAction(R.string.edit_lyrics, dismiss, "pencil") { edit() }
                if (available) MenuAction(R.string.attach_lyrics, dismiss, "paperclip") { attach() }
                FavoriteAction(song, dismiss, favorite)
                playbackActions(dismiss)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                current == null -> GlasmioProgressIndicator()
                current.isEmpty() -> Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PlayerText(stringResource(R.string.no_lyrics), style = GlasmioTheme.typography.titleLarge)
                    GlasmioButton({ attach() }) { PlayerText(stringResource(R.string.attach_lyrics)) }
                    GlasmioButton({ edit() }) { PlayerText(stringResource(R.string.edit_lyrics)) }
                }
                else -> LyricsList(current, song, service, preferences, delayMillis ?: 0L, timed, follow)
            }
        }
    }
    if (timing) {
        OffsetPicker(delayMillis ?: 0, { timing = false }) { changed ->
            delayMillis = changed
            viewModel.setLyricDelay(song.id, changed)
        }
    }
}

@Composable
private fun LyricsList(
    lines: List<LyricLine>,
    song: Song,
    service: PlaybackService,
    preferences: LibraryPreferences,
    offset: Long,
    timed: Boolean,
    follow: Boolean,
) {
    val list = rememberLazyListState()
    val clock = rememberLyricClock(lines, song.startPositionMillis + offset, service, list, preferences.lyricsDisplay.highlightWords)
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var reading by remember(follow) { mutableStateOf(false) }
    var placed by remember(lines) { mutableStateOf(false) }
    LaunchedEffect(dragging, follow) {
        if (dragging) reading = true
        else if (reading) {
            snapshotFlow { list.isScrollInProgress }.first { !it }
            delay(3000)
            reading = false
        }
    }
    val target = clock.anchorIndex
    LaunchedEffect(target, follow, reading, lines) {
        if (target >= 0 && follow && !reading) {
            if (placed) list.animateScrollToItem(target) else list.scrollToItem(target)
            placed = true
        }
    }
    val colors = GlasmioTheme.colors
    val base = GlasmioTheme.typography.bodyLarge.copy(
        fontWeight = FontWeight.Bold, fontSize = preferences.lyricSize.sp, lineHeight = 1.17.em,
        letterSpacing = 0.5.sp, color = colors.content, textDirection = TextDirection.Content,
    )
    val secondary = base.copy(fontSize = preferences.lyricsDisplay.companionSize.sp)
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
            blendMode = if (colors.isDark) BlendMode.Plus else BlendMode.SrcOver
        }.drawWithCache {
            val edge = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), endY = 60.dp.toPx())
            onDrawWithContent {
                drawContent()
                drawRect(edge, blendMode = BlendMode.DstOut)
            }
        },
        contentPadding = PaddingValues(top = if (timed) 48.dp else 12.dp),
    ) {
        itemsIndexed(lines) { index, line ->
            val active = !timed || clock.activeIndex == index
            val distance = if (!follow || reading || !timed) 0 else abs(target - index)
            val next = remember(clock, index) { clock.timeline.nextTime(index) }
            val rtl = remember(line) { TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(line.text, 0, line.text.length) }
            val main = base.copy(textAlign = if (rtl) TextAlign.Right else TextAlign.Left)
            Column(
                Modifier.fillMaxWidth().lyricFocus(active, distance, rtl)
                    .semantics { if (timed) selected = active }
                    .clickable(enabled = line.timeMillis >= 0) {
                        reading = false
                        service.seekTo((line.timeMillis + offset).coerceAtLeast(0L))
                    },
            ) {
                Verse(line, next, clock, active, rtl, preferences.lyricsDisplay.highlightWords, main, secondary)
                val notes = remember(line, preferences.lyricsDisplay) {
                    line.companions.filter { preferences.lyricsDisplay.shows(it.kind) }
                }
                if (notes.isNotEmpty()) {
                    Column(Modifier.padding(horizontal = 16.dp).offset(y = (-12).dp)) {
                        notes.forEach { PlayerText(it.text, style = secondary, color = colors.content.copy(alpha = 0.55f)) }
                    }
                }
            }
        }
        if (timed) item { Spacer(Modifier.fillParentMaxHeight()) }
    }
}

private val haze = Array(25) { level ->
    if (level == 0) null else BlurEffect(level * 0.5f, level * 0.5f, TileMode.Clamp)
}

@Composable
private fun Modifier.lyricFocus(current: Boolean, depth: Int, rtl: Boolean): Modifier {
    val emphasis by animateFloatAsState(if (current) 1f else 0f, springSpec, label = "Lyric emphasis")
    val clarity by animateFloatAsState(if (depth == 0) 1f else 0f, tween(150), label = "Reading mode")
    val blur by animateFloatAsState(if (current) 0f else depth.coerceAtMost(4) * 6f, tween(135), label = "Lyric depth")
    return graphicsLayer {
        val dim = 0.4f + clarity * 0.32f
        alpha = dim + (1f - dim) * emphasis.coerceIn(0f, 1f)
        transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.8f)
        scaleX = 0.98f + emphasis * 0.02f
        scaleY = scaleX
        renderEffect = haze[blur.roundToInt().coerceIn(haze.indices)]
    }
}

private val springSpec = androidx.compose.animation.core.spring<Float>(stiffness = 420f)

@Composable
private fun Verse(
    line: LyricLine,
    next: Long?,
    clock: LyricClock,
    active: Boolean,
    rtl: Boolean,
    highlight: Boolean,
    main: TextStyle,
    secondary: TextStyle,
) {
    val words = remember(line, next, highlight) { if (highlight) line.toAccompanistKaraokeLine(next) else null }
    if (words == null) {
        SyncedLineText(
            line = remember(line, next) { line.toAccompanistSyncedLine(next) },
            isLineRtl = rtl, textStyle = main, textColor = main.color, translationTextStyle = secondary,
        )
    } else {
        val label = remember(line.text) { AnnotatedString(line.text) }
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val rate = if (active && clock.animating) Modifier.preferredFrameRate(120f) else Modifier
        BoxWithConstraints(Modifier.fillMaxWidth().semantics { text = label }.padding(vertical = 4.dp)) {
            val density = LocalDensity.current
            val height = remember(label, main, maxWidth, density, measurer) {
                with(density) {
                    val width = (maxWidth - 32.dp).roundToPx().coerceAtLeast(1)
                    measurer.measure(label, main, constraints = androidx.compose.ui.unit.Constraints(maxWidth = width))
                        .size.height.toDp() + 16.dp
                }
            }
            KaraokeLineText(
                line = words, currentTimeProvider = { if (active) clock.wordTime else Int.MAX_VALUE },
                modifier = rate.heightIn(min = height), normalLineTextStyle = main,
                textMeasurer = rememberTextMeasurer(cacheSize = 1), activeColor = main.color, showPhonetic = false,
            )
        }
    }
}

@Composable
private fun OffsetPicker(value: Long, close: () -> Unit, update: (Long) -> Unit) {
    var draft by remember(value) { mutableLongStateOf(value) }
    val limit = MAX_LYRIC_DELAY_MILLIS
    val step = LYRIC_DELAY_STEP_MILLIS
    ChoiceDialog(R.string.lyric_timing, close) {
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerText(stringResource(R.string.lyric_delay_value, draft * 0.001))
                GlasmioSlider(
                    draft.toFloat(), { draft = (it / step).roundToLong() * step },
                    valueRange = -limit.toFloat()..limit.toFloat(), onValueChangeFinished = { update(draft) },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlasmioButton({ update((draft - step).coerceAtLeast(-limit)) }, enabled = draft > -limit) {
                        PlayerText(stringResource(R.string.lyric_earlier))
                    }
                    GlasmioButton({ update((draft + step).coerceAtMost(limit)) }, enabled = draft < limit) {
                        PlayerText(stringResource(R.string.lyric_later))
                    }
                }
            }
        }
        DialogOption(R.string.lyric_reset_timing) {
            draft = 0
            update(0)
        }
    }
}
