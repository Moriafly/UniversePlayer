package com.moriafly.universeplayer.ui.library

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.ListeningRange
import com.moriafly.universeplayer.data.library.ListeningRank
import com.moriafly.universeplayer.data.library.ListeningReport
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

private enum class Period(val title: Int) {
    TODAY(R.string.listening_today),
    WEEK(R.string.listening_week),
    MONTH_DAYS(R.string.listening_thirty_days),
    MONTH(R.string.listening_month),
    YEAR(R.string.listening_year),
    ALL(R.string.listening_all),
    CUSTOM(R.string.listening_custom),
}

@Composable
internal fun ListeningStatistics(
    detail: String,
    viewModel: PlayerViewModel,
    listState: LazyListState,
    bottomPadding: Dp,
    songs: List<Song>,
    onPlay: (Song) -> Unit,
    onOpenDetail: (String) -> Unit,
    onBack: () -> Unit,
) {
    val calendar by produceState(ZoneId.systemDefault() to LocalDate.now()) {
        while (true) {
            val zone = ZoneId.systemDefault()
            value = zone to LocalDate.now(zone)
            delay(15_000)
        }
    }
    val (zone, today) = calendar
    var period by rememberSaveable { mutableStateOf(Period.WEEK) }
    var customStart by rememberSaveable { mutableStateOf(today.minusDays(6).toString()) }
    var customEnd by rememberSaveable { mutableStateOf(today.toString()) }
    var choosingPeriod by rememberSaveable { mutableStateOf(false) }
    var editingCustom by rememberSaveable { mutableStateOf(false) }
    val first = when (period) {
        Period.TODAY -> today
        Period.WEEK -> today.minusDays(6)
        Period.MONTH_DAYS -> today.minusDays(29)
        Period.MONTH -> today.withDayOfMonth(1)
        Period.YEAR -> today.withDayOfYear(1)
        Period.ALL -> null
        Period.CUSTOM -> parseDate(customStart)
    }
    val last = when (period) {
        Period.ALL -> null
        Period.CUSTOM -> parseDate(customEnd)
        else -> today
    }
    val range = remember(first, last, zone) { ListeningRange(first, last, zone) }
    val report = key(range) {
        remember(viewModel, range) { viewModel.observeListeningReport(range) }
            .collectAsStateWithLifecycle(initialValue = null).value
    }
    val byId = remember(songs) { songs.associateBy(Song::id) }
    val dateFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val timeFormat = remember(zone) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone) }
    val periodLabel = if (period == Period.CUSTOM && first != null && last != null) {
        stringResource(R.string.listening_range_label, dateFormat.format(first), dateFormat.format(last))
    } else stringResource(period.title)

    Column(Modifier.fillMaxSize()) {
        PageTitle(
            stringResource(
                when (detail) {
                    "history" -> R.string.listening_history
                    "daily" -> R.string.listening_daily
                    else -> R.string.listening_stats
                },
            ),
            onBack = onBack,
        )
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(start = 20.dp, top = 12.dp, end = 20.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                GlasmioGroupedList {
                    GlasmioListRow(
                        title = stringResource(R.string.listening_period),
                        detail = periodLabel.takeUnless { period == Period.CUSTOM },
                        subtitle = periodLabel.takeIf { period == Period.CUSTOM },
                        onClick = { choosingPeriod = true },
                        showTopSeparator = false,
                    )
                }
            }
            when {
                report == null -> item {
                    Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                        GlasmioProgressIndicator()
                    }
                }
                report.days.isEmpty() -> item {
                    PlayerText(
                        stringResource(R.string.listening_empty),
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = GlasmioTheme.colors.secondaryContent,
                    )
                }
                detail == "history" -> items(report.history, key = { it.id }) { record ->
                    val song = byId[record.trackId]
                    val timestamp = timeFormat.format(Instant.ofEpochMilli(record.lastListenedAt))
                    GlasmioListRow(
                        title = record.title,
                        subtitle = if (record.artist.isBlank()) timestamp else "${record.artist} · $timestamp",
                        detail = elapsedLabel(record.listenedMillis),
                        leading = song?.let { { Cover(it, Modifier.size(38.dp), pixels = 128) } },
                        onClick = song?.let { { onPlay(it) } },
                    )
                }
                detail == "daily" -> items(report.days, key = { it.date.toEpochDay() }) { day ->
                    GlasmioListRow(
                        title = dateFormat.format(day.date),
                        subtitle = stringResource(R.string.listening_day_counts, day.plays, day.completions),
                        detail = elapsedLabel(day.listenedMillis),
                    )
                }
                else -> listeningOverview(report, onOpenDetail) { rank ->
                    byId[rank.id]?.let { { onPlay(it) } }
                }
            }
        }
    }
    if (choosingPeriod) {
        ChoiceDialog(R.string.listening_period, { choosingPeriod = false }) {
            items(Period.entries, key = { it.name }) { option ->
                GlasmioListRow(
                    title = stringResource(option.title),
                    detail = stringResource(R.string.listening_current).takeIf { option == period },
                    onClick = {
                        choosingPeriod = false
                        if (option == Period.CUSTOM) editingCustom = true else period = option
                    },
                    showDisclosure = option == Period.CUSTOM,
                )
            }
        }
    }
    if (editingCustom) {
        ListeningRangeEditor(
            firstDate = customStart,
            lastDate = customEnd,
            onDismiss = { editingCustom = false },
            onApply = { start, end ->
                customStart = start.toString()
                customEnd = end.toString()
                period = Period.CUSTOM
                editingCustom = false
            },
        )
    }
}

private fun LazyListScope.listeningOverview(
    report: ListeningReport,
    onOpenDetail: (String) -> Unit,
    playAction: (ListeningRank) -> (() -> Unit)?,
) {
    item {
        GlasmioGroupedList {
            GlasmioListRow(stringResource(R.string.listening_time), detail = elapsedLabel(report.listenedMillis), showTopSeparator = false)
            GlasmioListRow(stringResource(R.string.listening_plays), detail = report.plays.toString())
            GlasmioListRow(stringResource(R.string.listening_completions), detail = report.completions.toString())
        }
    }
    item {
        GlasmioGroupedList {
            GlasmioListRow(
                stringResource(R.string.listening_history),
                onClick = { onOpenDetail("history") },
                showTopSeparator = false,
            )
            GlasmioListRow(stringResource(R.string.listening_daily), onClick = { onOpenDetail("daily") })
        }
    }
    item {
        PlayerText(
            stringResource(R.string.listening_count_rule),
            modifier = Modifier.padding(horizontal = 16.dp),
            style = GlasmioTheme.typography.bodySmall,
            color = GlasmioTheme.colors.secondaryContent,
        )
    }
    listeningRanking(R.string.listening_top_tracks, report.tracks, playAction)
    listeningRanking(R.string.listening_top_artists, report.artists)
    listeningRanking(R.string.listening_top_albums, report.albums)
}

private fun LazyListScope.listeningRanking(
    title: Int,
    ranks: List<ListeningRank>,
    action: ((ListeningRank) -> (() -> Unit)?)? = null,
) {
    if (ranks.isEmpty()) return
    item(key = title) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PlayerText(
                stringResource(title),
                modifier = Modifier.padding(horizontal = 16.dp),
                style = GlasmioTheme.typography.titleMedium,
            )
            GlasmioGroupedList {
                ranks.take(5).forEachIndexed { index, rank ->
                    GlasmioListRow(
                        title = rank.title,
                        subtitle = rank.subtitle.takeIf(String::isNotBlank),
                        detail = elapsedLabel(rank.listenedMillis),
                        onClick = action?.invoke(rank),
                        showTopSeparator = index > 0,
                    )
                }
            }
        }
    }
}

@Composable
private fun ListeningRangeEditor(
    firstDate: String,
    lastDate: String,
    onDismiss: () -> Unit,
    onApply: (LocalDate, LocalDate) -> Unit,
) {
    var startText by rememberSaveable { mutableStateOf(firstDate) }
    var endText by rememberSaveable { mutableStateOf(lastDate) }
    val first = parseDate(startText)
    val last = parseDate(endText)
    val valid = first != null && last != null && !last.isBefore(first)
    GlasmioAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.listening_custom),
        buttons = listOf(
            GlasmioAlertButtonSpec(stringResource(R.string.cancel), onDismiss, GlasmioAlertButtonRole.Cancel),
            GlasmioAlertButtonSpec(
                stringResource(R.string.listening_apply),
                onClick = { if (first != null && last != null && valid) onApply(first, last) },
                enabled = valid,
            ),
        ),
    ) {
        Column {
            PlayerText(stringResource(R.string.listening_start_date))
            GlasmioTextField(startText, { startText = it.take(10) }, placeholder = "YYYY-MM-DD")
            PlayerText(stringResource(R.string.listening_end_date))
            GlasmioTextField(endText, { endText = it.take(10) }, placeholder = "YYYY-MM-DD")
            if (!valid) PlayerText(
                stringResource(R.string.listening_invalid_dates),
                style = GlasmioTheme.typography.bodySmall,
                color = GlasmioTheme.colors.destructive,
            )
        }
    }
}

private fun parseDate(value: String): LocalDate? =
    value.takeIf { it.length == 10 }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun elapsedLabel(millis: Long): String = DateUtils.formatElapsedTime(millis / 1_000L)
