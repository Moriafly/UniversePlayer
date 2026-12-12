package com.moriafly.universeplayer.ui.screen.smartplaylist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.library.SmartPlaylistOrder
import com.moriafly.universeplayer.data.library.SmartPlaylistRule
import com.moriafly.universeplayer.data.library.SmartPlaylistRuleConverter
import com.moriafly.universeplayer.data.library.SmartPlaylistRules
import com.moriafly.universeplayer.data.library.SmartRuleField
import com.moriafly.universeplayer.data.library.SmartRuleInput
import com.moriafly.universeplayer.data.library.SmartRuleOperator
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.sheetContentPadding
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdge
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import java.util.UUID

private val rulesConverter = SmartPlaylistRuleConverter()
private val smartRulesSaver = Saver<SmartPlaylistRules, String>(
    save = { rulesConverter.encode(it) },
    restore = rulesConverter::decode,
)
private val smartRuleSaver = Saver<SmartPlaylistRule, String>(
    save = { rulesConverter.encode(SmartPlaylistRules(listOf(it))) },
    restore = { rulesConverter.decode(it).rules.singleOrNull() },
)

@Composable
internal fun SmartPlaylistEditorScreen(
    playlist: Playlist?,
    viewModel: PlayerViewModel,
    onDismiss: () -> Unit,
    onSaved: (UUID) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(playlist?.name.orEmpty()) }
    var draft by rememberSaveable(stateSaver = smartRulesSaver) {
        mutableStateOf(playlist?.smartRules ?: SmartPlaylistRules(listOf(SmartPlaylistRule(SmartRuleField.FAVORITE))))
    }
    var trackLimit by rememberSaveable { mutableStateOf(draft.trackLimit?.toString().orEmpty()) }
    var minutesLimit by rememberSaveable { mutableStateOf(draft.minutesLimit?.toString().orEmpty()) }
    var ruleIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val rules = draft.copy(trackLimit = trackLimit.toIntOrNull(), minutesLimit = minutesLimit.toIntOrNull())
    val valid = rules.isValid && (trackLimit.isBlank() || rules.trackLimit != null) &&
        (minutesLimit.isBlank() || rules.minutesLimit != null)
    val title = stringResource(if (playlist == null) R.string.new_smart_playlist else R.string.edit_smart_playlist)
    val dismiss = { if (!saving) onDismiss() }

    val listState = rememberLazyListState()
    GlasmioBottomSheet(
        onDismissRequest = dismiss,
        title = title,
        fitContent = true,
        topBarBlurProgress = rememberGlasmioHeaderScrollEdge(listState),
        topBar = {
            GlasmioSheetTopToolbar(
                title,
                navigation = { PlayerIcon(R.drawable.ic_down, R.string.close, dismiss, enabled = !saving) },
                actions = {
                    GlasmioButton(
                        enabled = name.isNotBlank() && valid && !saving,
                        onClick = {
                            saving = true
                            viewModel.saveSmartPlaylist(name, rules, playlist?.id) { id ->
                                saving = false
                                if (id != null) onSaved(id)
                            }
                        },
                    ) { PlayerText(stringResource(R.string.save)) }
                },
            )
        },
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 610.dp),
            state = listState,
            contentPadding = sheetContentPadding(horizontal = 18.dp, top = 6.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                GlasmioTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = stringResource(R.string.name),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (playlist == null) item {
                val options = SmartPlaylistPreset.entries
                val names = options.associateWith { stringResource(it.label) }
                SmartChoice(R.string.smart_playlist_presets, null, names) { preset ->
                    draft = preset.definition
                    trackLimit = draft.trackLimit?.toString().orEmpty()
                    minutesLimit = draft.minutesLimit?.toString().orEmpty()
                    if (name.isBlank()) name = names.getValue(preset)
                }
            }
            item {
                SmartChoice(
                    R.string.smart_match,
                    draft.matchAny,
                    mapOf(false to stringResource(R.string.smart_match_all), true to stringResource(R.string.smart_match_any)),
                ) { draft = draft.copy(matchAny = it) }
            }
            itemsIndexed(draft.rules) { index, rule ->
                GlasmioListRow(
                    title = stringResource(rule.field.label),
                    subtitle = smartRuleDescription(rule),
                    onClick = { ruleIndex = index },
                )
            }
            item {
                GlasmioButton({ ruleIndex = -1 }, Modifier.fillMaxWidth()) {
                    PlayerText(stringResource(R.string.smart_add_rule))
                }
            }
            item {
                GlasmioGroupedList {
                    SmartChoice(
                        R.string.sort,
                        draft.order,
                        SmartPlaylistOrder.entries.associateWith { stringResource(it.label) },
                    ) { draft = draft.copy(order = it) }
                    SmartChoice(
                        R.string.smart_sort_direction,
                        draft.descending,
                        mapOf(false to stringResource(R.string.smart_ascending), true to stringResource(R.string.sort_descending)),
                    ) { draft = draft.copy(descending = it) }
                }
            }
            item { LimitField(R.string.smart_track_limit, trackLimit) { trackLimit = it } }
            item { LimitField(R.string.smart_time_limit, minutesLimit) { minutesLimit = it } }
            item {
                if (valid) key(rules) { SmartPlaylistPreview(rules, viewModel) }
            }
        }
    }

    ruleIndex?.let { index ->
        SmartRuleEditor(
            initial = draft.rules.getOrNull(index),
            onDismiss = { ruleIndex = null },
            onSave = { rule ->
                val edited = draft.rules.toMutableList()
                if (index < 0) edited.add(rule) else edited[index] = rule
                draft = draft.copy(rules = edited)
                ruleIndex = null
            },
            onRemove = {
                draft = draft.copy(rules = draft.rules.filterIndexed { position, _ -> position != index })
                ruleIndex = null
            },
        )
    }
}

@Composable
private fun SmartRuleEditor(
    initial: SmartPlaylistRule?,
    onDismiss: () -> Unit,
    onSave: (SmartPlaylistRule) -> Unit,
    onRemove: () -> Unit,
) {
    var rule by rememberSaveable(stateSaver = smartRuleSaver) {
        mutableStateOf(initial ?: SmartPlaylistRule(SmartRuleField.TITLE))
    }
    val title = stringResource(if (initial == null) R.string.smart_add_rule else R.string.smart_edit_rule)
    val listState = rememberLazyListState()
    GlasmioBottomSheet(
        onDismissRequest = onDismiss,
        title = title,
        fitContent = true,
        topBarBlurProgress = rememberGlasmioHeaderScrollEdge(listState),
        topBar = {
            GlasmioSheetTopToolbar(
                title,
                navigation = { PlayerIcon(R.drawable.ic_back, R.string.back, onDismiss) },
                actions = {
                    GlasmioButton(enabled = rule.isValid, onClick = { onSave(rule.copy(value = rule.value.trim())) }) {
                        PlayerText(stringResource(R.string.smart_save_rule))
                    }
                },
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            state = listState,
            contentPadding = sheetContentPadding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                GlasmioGroupedList {
                    SmartChoice(
                        R.string.smart_rule_field,
                        rule.field,
                        SmartRuleField.entries.associateWith { stringResource(it.label) },
                    ) { field ->
                        if (field != rule.field) rule = SmartPlaylistRule(field)
                    }
                    SmartChoice(
                        R.string.smart_rule_condition,
                        rule.operator,
                        rule.field.input.operators.associateWith { stringResource(it.label(rule.field)) },
                    ) { rule = rule.copy(operator = it) }
                }
            }
            val input = rule.field.input
            if (input != SmartRuleInput.FAVORITE) item {
                val label = when (input) {
                    SmartRuleInput.DAYS -> R.string.smart_rule_days
                    SmartRuleInput.NUMBER -> if (rule.field == SmartRuleField.DURATION) R.string.smart_rule_seconds
                    else R.string.smart_rule_number
                    else -> R.string.smart_rule_text
                }
                GlasmioTextField(
                    value = rule.value,
                    onValueChange = { value ->
                        if (input == SmartRuleInput.TEXT || value.all { it.isDigit() }) rule = rule.copy(value = value)
                    },
                    placeholder = stringResource(label),
                    keyboardOptions = if (input == SmartRuleInput.TEXT) KeyboardOptions.Default
                    else KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (initial != null) item {
                GlasmioButton(onRemove, Modifier.fillMaxWidth()) {
                    PlayerText(stringResource(R.string.smart_remove_rule), color = GlasmioTheme.colors.destructive)
                }
            }
        }
    }
}

@Composable
private fun SmartPlaylistPreview(rules: SmartPlaylistRules, viewModel: PlayerViewModel) {
    val flow = remember(rules, viewModel) { viewModel.observeSmartPlaylist(rules) }
    val matches by flow.collectAsStateWithLifecycle(initialValue = null)
    val tracks = matches
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GlasmioSectionTitle(stringResource(R.string.smart_preview))
        if (tracks == null) {
            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { GlasmioProgressIndicator() }
        } else if (tracks.isEmpty()) {
            PlayerText(stringResource(R.string.smart_playlist_empty), color = GlasmioTheme.colors.secondaryContent)
        } else {
            PlayerText(
                pluralStringResource(R.plurals.song_count, tracks.size, tracks.size),
                color = GlasmioTheme.colors.secondaryContent,
            )
            GlasmioGroupedList {
                tracks.take(5).forEach { track ->
                    GlasmioListRow(title = track.title, subtitle = track.artist.takeIf(String::isNotBlank), showDisclosure = false)
                }
            }
        }
    }
}

@Composable
private fun LimitField(label: Int, value: String, onValueChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GlasmioSectionTitle(stringResource(label))
        GlasmioTextField(
            value = value,
            onValueChange = { text -> if (text.all { it.isDigit() }) onValueChange(text) },
            placeholder = stringResource(R.string.smart_no_limit),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        if (value.isNotEmpty() && (value.toIntOrNull() ?: 0) <= 0) {
            PlayerText(stringResource(R.string.smart_invalid_limit), color = GlasmioTheme.colors.destructive)
        }
    }
}

@Composable
private fun smartRuleDescription(rule: SmartPlaylistRule): String {
    val label = stringResource(rule.operator.label(rule.field))
    return when (rule.field.input) {
        SmartRuleInput.FAVORITE -> label
        SmartRuleInput.DAYS -> {
            val quantity = rule.value.toLongOrNull()?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0
            pluralStringResource(
                if (rule.operator == SmartRuleOperator.IN_LAST_DAYS) R.plurals.smart_rule_in_last_summary
                else R.plurals.smart_rule_outside_last_summary,
                quantity,
                rule.value,
            )
        }
        else -> {
            val value = if (rule.field == SmartRuleField.DURATION) stringResource(R.string.smart_rule_seconds_value, rule.value)
            else rule.value
            stringResource(R.string.smart_rule_detail, label, value)
        }
    }
}

@Composable
private fun <T> SmartChoice(title: Int, selected: T?, options: Map<T, String>, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    GlasmioMenu(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        itemCount = options.size,
        anchor = { open -> GlasmioListRow(title = stringResource(title), detail = options[selected], onClick = open) },
        content = { _, close ->
            options.forEach { (value, label) ->
                GlasmioMenuItem(title = label, onClick = {
                    close()
                    onSelect(value)
                })
            }
        },
    )
}

private enum class SmartPlaylistPreset(val label: Int, val definition: SmartPlaylistRules) {
    FAVORITES(R.string.favorites, SmartPlaylistRules(listOf(SmartPlaylistRule(SmartRuleField.FAVORITE)))),
    RECENTLY_ADDED(
        R.string.recently_added,
        SmartPlaylistRules(listOf(SmartPlaylistRule(SmartRuleField.ADDED, value = "30")), order = SmartPlaylistOrder.ADDED, descending = true),
    ),
    RECENTLY_PLAYED(
        R.string.history,
        SmartPlaylistRules(
            listOf(SmartPlaylistRule(SmartRuleField.LAST_PLAYED, value = "30")),
            order = SmartPlaylistOrder.LAST_PLAYED,
            descending = true,
        ),
    ),
    MOST_PLAYED(
        R.string.most_played,
        SmartPlaylistRules(
            listOf(SmartPlaylistRule(SmartRuleField.PLAY_COUNT, value = "1")),
            order = SmartPlaylistOrder.PLAY_COUNT,
            descending = true,
            trackLimit = 25,
        ),
    ),
}

private val SmartRuleField.label: Int
    get() = when (this) {
        SmartRuleField.TITLE -> R.string.sort_title
        SmartRuleField.ARTIST -> R.string.sort_artist
        SmartRuleField.ALBUM -> R.string.sort_album
        SmartRuleField.GENRE -> R.string.smart_rule_genre
        SmartRuleField.FOLDER -> R.string.smart_rule_folder
        SmartRuleField.FAVORITE -> R.string.favorite
        SmartRuleField.PLAY_COUNT -> R.string.smart_rule_play_count
        SmartRuleField.DURATION -> R.string.sort_duration
        SmartRuleField.ADDED -> R.string.sort_added
        SmartRuleField.LAST_PLAYED -> R.string.smart_rule_last_played
    }

private val SmartPlaylistOrder.label: Int
    get() = when (this) {
        SmartPlaylistOrder.TITLE -> R.string.sort_title
        SmartPlaylistOrder.ARTIST -> R.string.sort_artist
        SmartPlaylistOrder.ALBUM -> R.string.sort_album
        SmartPlaylistOrder.ADDED -> R.string.sort_added
        SmartPlaylistOrder.LAST_PLAYED -> R.string.smart_rule_last_played
        SmartPlaylistOrder.PLAY_COUNT -> R.string.smart_rule_play_count
        SmartPlaylistOrder.DURATION -> R.string.sort_duration
    }

private fun SmartRuleOperator.label(field: SmartRuleField): Int = when (this) {
    SmartRuleOperator.IS -> if (field == SmartRuleField.FAVORITE) R.string.smart_rule_is_favorite else R.string.smart_rule_is
    SmartRuleOperator.IS_NOT -> if (field == SmartRuleField.FAVORITE) R.string.smart_rule_not_favorite else R.string.smart_rule_is_not
    SmartRuleOperator.CONTAINS -> R.string.smart_rule_contains
    SmartRuleOperator.DOES_NOT_CONTAIN -> R.string.smart_rule_excludes
    SmartRuleOperator.AT_LEAST -> R.string.smart_rule_at_least
    SmartRuleOperator.AT_MOST -> R.string.smart_rule_at_most
    SmartRuleOperator.IN_LAST_DAYS -> R.string.smart_rule_in_last_days
    SmartRuleOperator.NOT_IN_LAST_DAYS -> R.string.smart_rule_not_in_last_days
}
