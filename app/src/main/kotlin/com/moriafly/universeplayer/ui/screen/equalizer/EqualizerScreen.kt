package com.moriafly.universeplayer.ui.screen.equalizer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.equalizer.EqualizerFileType
import com.moriafly.universeplayer.data.equalizer.MaxEqualizerPresetName
import com.moriafly.universeplayer.data.equalizer.MaxEqualizerPresets
import com.moriafly.universeplayer.playback.EqualizerBand
import com.moriafly.universeplayer.playback.EqualizerFilter
import com.moriafly.universeplayer.playback.EqualizerMode
import com.moriafly.universeplayer.playback.EqualizerProfile
import com.moriafly.universeplayer.playback.EqualizerResponse
import com.moriafly.universeplayer.playback.PlaybackFormat
import com.moriafly.universeplayer.playback.equalizerFrequencies
import com.moriafly.universeplayer.playback.equalizerResponse
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.DialogOption
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.OptionsMenu
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonLayout
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class EqualizerPage(val title: Int) {
    CONTROLS(R.string.equalizer),
    MODE(R.string.eq_mode),
    PRESETS(R.string.eq_presets),
    RESPONSE(R.string.eq_response),
    EXPORT(R.string.eq_export),
    CONVOLUTION(R.string.convolution_reverb),
    DYNAMICS(R.string.eq_dynamics),
}

@Composable
internal fun EqualizerScreen(
    onDismiss: () -> Unit,
    viewModel: EqualizerViewModel = viewModel(),
) {
    val documents = LocalPlayerDocuments.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val profile = state.profile
    val format by viewModel.outputFormat.collectAsStateWithLifecycle()
    val sampleRate = (format as? PlaybackFormat.Pcm)?.sampleRateHz ?: 48_000
    var page by rememberSaveable { mutableStateOf(EqualizerPage.CONTROLS) }
    var bandIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val setProfile = viewModel::setEqualizer
    ChoiceDialog(page.title, { if (page == EqualizerPage.CONTROLS) onDismiss() else page = EqualizerPage.CONTROLS }) {
        when (page) {
            EqualizerPage.CONTROLS -> {
                item {
                    GlasmioGroupedList {
                        GlasmioSwitchPreference(
                            title = { PlayerText(stringResource(R.string.eq_enabled)) },
                            checked = profile.enabled,
                            onCheckedChange = { setProfile(profile.copy(enabled = it)) },
                        )
                        GlasmioListRow(
                            title = stringResource(R.string.eq_mode),
                            detail = stringResource(profile.mode.label),
                            onClick = { page = EqualizerPage.MODE },
                        )
                        GlasmioListRow(title = stringResource(R.string.eq_presets), onClick = { page = EqualizerPage.PRESETS })
                        GlasmioListRow(title = stringResource(R.string.eq_response), onClick = { page = EqualizerPage.RESPONSE })
                        GlasmioListRow(title = stringResource(R.string.convolution_reverb), onClick = { page = EqualizerPage.CONVOLUTION })
                        GlasmioListRow(title = stringResource(R.string.eq_dynamics), onClick = { page = EqualizerPage.DYNAMICS })
                    }
                }
                if (format != null && format !is PlaybackFormat.Pcm) item {
                    EqualizerNote(stringResource(R.string.eq_pcm_only))
                }
                item {
                    EqualizerSlider(
                        title = stringResource(R.string.eq_preamp),
                        value = profile.preampDb.toFloat(),
                        range = EqualizerProfile.PreampRange.start.toFloat()..EqualizerProfile.PreampRange.endInclusive.toFloat(),
                    ) { setProfile(profile.copy(preampDb = (it * 2f).roundToInt() / 2.0)) }
                    GlasmioGroupedList {
                        GlasmioSwitchPreference(
                            title = { PlayerText(stringResource(R.string.eq_headroom)) },
                            checked = profile.automaticHeadroom,
                            onCheckedChange = { setProfile(profile.copy(automaticHeadroom = it)) },
                        )
                    }
                }
                if (profile.mode == EqualizerMode.GRAPHIC) {
                    items(equalizerFrequencies.size) { index ->
                        EqualizerSlider(
                            title = hz(equalizerFrequencies[index].toDouble()),
                            value = profile.graphicGains[index].toFloat(),
                            range = -12f..12f,
                        ) { value ->
                            val gains = profile.graphicGains.toMutableList().apply { this[index] = value.roundToInt() }
                            setProfile(profile.copy(graphicGains = gains))
                        }
                    }
                } else {
                    item {
                        GlasmioListRow(
                            title = stringResource(R.string.eq_add_filter),
                            onClick = { bandIndex = -1 },
                            enabled = profile.bands.size < EqualizerProfile.MaxBands,
                        )
                    }
                    items(profile.bands.size) { index ->
                        val band = profile.bands[index]
                        val frequency = if (band.frequencyHz < sampleRate / 2.0 || format !is PlaybackFormat.Pcm) {
                            hz(band.frequencyHz)
                        } else stringResource(R.string.eq_above_nyquist, hz(band.frequencyHz))
                        GlasmioListRow(
                            title = stringResource(R.string.eq_filter_item, index + 1, stringResource(band.filter.label)),
                            subtitle = if (band.filter.usesGain) {
                                stringResource(R.string.eq_filter_gain_summary, frequency, db(band.gainDb), band.q)
                            } else stringResource(R.string.eq_filter_summary, frequency, band.q),
                            detail = stringResource(R.string.eq_filter_off).takeUnless { band.enabled },
                            onClick = { bandIndex = index },
                        )
                    }
                }
                item {
                    GlasmioGroupedList {
                        GlasmioListRow(stringResource(R.string.eq_import), onClick = documents::openEqualizer, showTopSeparator = false)
                        GlasmioListRow(stringResource(R.string.eq_export), onClick = { page = EqualizerPage.EXPORT })
                    }
                }
            }
            EqualizerPage.CONVOLUTION -> item {
                ConvolutionControls(viewModel, format, documents::openImpulseResponse)
            }
            EqualizerPage.DYNAMICS -> {
                dynamicsControls(profile, setProfile)
                item { EqualizerNote(stringResource(R.string.eq_dynamics_pcm_only)) }
            }
            EqualizerPage.MODE -> items(EqualizerMode.entries) { mode ->
                GlasmioListRow(
                    title = stringResource(mode.label),
                    modifier = Modifier.semantics { selected = profile.mode == mode },
                    onClick = {
                        setProfile(profile.copy(mode = mode))
                        page = EqualizerPage.CONTROLS
                    },
                    showDisclosure = false,
                )
            }
            EqualizerPage.PRESETS -> {
                item {
                    GlasmioListRow(
                        stringResource(R.string.eq_save_preset),
                        onClick = { naming = true },
                        enabled = state.presets.size < MaxEqualizerPresets,
                    )
                }
                items(builtInEqualizer) { setting ->
                    GlasmioListRow(
                        title = stringResource(setting.first),
                        onClick = {
                            setProfile(profile.copy(enabled = true, mode = EqualizerMode.GRAPHIC, graphicGains = setting.second))
                            page = EqualizerPage.CONTROLS
                        },
                        showDisclosure = false,
                    )
                }
                items(state.presets, key = { it.id }) { preset ->
                    GlasmioListRow(
                        title = preset.name,
                        subtitle = stringResource(preset.profile.mode.label),
                        onClick = {
                            viewModel.loadEqualizerPreset(preset.id)
                            page = EqualizerPage.CONTROLS
                        },
                        trailing = {
                            OptionsMenu(itemCount = 2) { close ->
                                MenuAction(R.string.rename, close) { renaming = preset.id.toString() }
                                MenuAction(R.string.eq_delete_preset, close) { deleting = preset.id.toString() }
                            }
                        },
                    )
                }
            }
            EqualizerPage.RESPONSE -> item { EqualizerResponsePane(profile, sampleRate) }
            EqualizerPage.EXPORT -> {
                DialogOption(R.string.eq_export_json) { viewModel.requestEqualizerExport(EqualizerFileType.NATIVE) }
                DialogOption(R.string.eq_export_text) { viewModel.requestEqualizerExport(EqualizerFileType.FILTER_TEXT) }
            }
        }
    }
    bandIndex?.let { index ->
        key(index) {
            EqualizerBandEditor(
                original = profile.bands.getOrNull(index),
                onDismiss = { bandIndex = null },
                onSave = { band ->
                    val bands = profile.bands.toMutableList()
                    if (index < 0) bands.add(band) else bands[index] = band
                    setProfile(profile.copy(bands = bands))
                    bandIndex = null
                },
                onDelete = if (index < 0) null else {
                    {
                        setProfile(profile.copy(bands = profile.bands.filterIndexed { i, _ -> i != index }))
                        bandIndex = null
                    }
                },
            )
        }
    }
    if (naming) EqualizerNameDialog(R.string.eq_save_preset, "", { naming = false }) {
        viewModel.saveEqualizerPreset(it)
        naming = false
    }
    state.presets.firstOrNull { it.id.toString() == renaming }?.let { preset ->
        key(preset.id) {
            EqualizerNameDialog(R.string.rename, preset.name, { renaming = null }) {
                viewModel.renameEqualizerPreset(preset.id, it)
                renaming = null
            }
        }
    }
    state.presets.firstOrNull { it.id.toString() == deleting }?.let { preset ->
        GlasmioAlertDialog(
            onDismissRequest = { deleting = null },
            title = stringResource(R.string.eq_delete_preset),
            message = preset.name,
            buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), { deleting = null }, GlasmioAlertButtonRole.Cancel),
                GlasmioAlertButtonSpec(stringResource(R.string.eq_remove), {
                    viewModel.deleteEqualizerPreset(preset.id)
                    deleting = null
                }, GlasmioAlertButtonRole.Destructive),
            ),
        )
    }
}

@Composable
private fun ConvolutionControls(
    viewModel: EqualizerViewModel,
    format: PlaybackFormat?,
    onChooseImpulse: () -> Unit,
) {
    val state by viewModel.convolution.collectAsStateWithLifecycle()
    val value = state.value
    val hasImpulse = value.response != null
    val canEdit = hasImpulse && !state.updatingImpulse
    GlasmioGroupedList {
        GlasmioSwitchPreference(
            title = { PlayerText(stringResource(R.string.convolution_reverb)) },
            checked = value.enabled,
            isEnabled = canEdit,
            onCheckedChange = viewModel::setConvolutionEnabled,
        )
        GlasmioListRow(
            title = stringResource(R.string.impulse_response),
            subtitle = when {
                state.updatingImpulse -> stringResource(R.string.impulse_response_loading)
                hasImpulse -> value.response?.title
                else -> stringResource(R.string.impulse_response_select)
            },
            enabled = !state.updatingImpulse,
            onClick = onChooseImpulse,
        )
        GlasmioListRow(
            title = stringResource(R.string.impulse_response_clear),
            enabled = canEdit,
            showDisclosure = false,
            onClick = viewModel::removeImpulse,
        )
    }
    val mixTitle = stringResource(R.string.convolution_mix)
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(mixTitle)
            PlayerText(
                java.text.NumberFormat.getPercentInstance().format(value.wetMix),
                color = GlasmioTheme.colors.secondaryContent,
            )
        }
        GlasmioSlider(
            value = value.wetMix,
            onValueChange = viewModel::setConvolutionMix,
            enabled = canEdit,
            modifier = Modifier.semantics { contentDescription = mixTitle },
        )
    }
    if (format != null && format !is PlaybackFormat.Pcm) {
        EqualizerNote(stringResource(R.string.convolution_pcm_only))
    }
}

private val builtInEqualizer = listOf(
    R.string.equalizer_flat to listOf(0, 0, 0, 0, 0),
    R.string.equalizer_bass to listOf(5, 3, 0, -1, 0),
    R.string.equalizer_vocal to listOf(-3, -1, 4, 3, 0),
    R.string.equalizer_bright to listOf(0, 0, 0, 3, 5),
)

@Composable
private fun EqualizerSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(title)
            PlayerText(db(value.toDouble()), color = GlasmioTheme.colors.secondaryContent)
        }
        GlasmioSlider(value, onChange, modifier = Modifier.semantics { contentDescription = title }, valueRange = range)
    }
}

@Composable
private fun EqualizerBandEditor(
    original: EqualizerBand?,
    onDismiss: () -> Unit,
    onSave: (EqualizerBand) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val initial = original ?: EqualizerBand()
    var filter by rememberSaveable { mutableStateOf(initial.filter) }
    var enabled by rememberSaveable { mutableStateOf(initial.enabled) }
    var frequency by rememberSaveable { mutableStateOf(initial.frequencyHz.toString()) }
    var gain by rememberSaveable { mutableStateOf(initial.gainDb.toString()) }
    var quality by rememberSaveable { mutableStateOf(initial.q.toString()) }
    var choosingType by rememberSaveable { mutableStateOf(false) }
    val band = runCatching {
        EqualizerBand(
            filter = filter,
            frequencyHz = frequency.trim().replace(',', '.').toDouble(),
            gainDb = if (filter.usesGain) gain.trim().replace(',', '.').toDouble() else 0.0,
            q = quality.trim().replace(',', '.').toDouble(),
            enabled = enabled,
        )
    }.getOrNull()
    val close = GlasmioAlertButtonSpec(stringResource(R.string.cancel), onDismiss, GlasmioAlertButtonRole.Cancel)
    val save = GlasmioAlertButtonSpec(stringResource(R.string.save), { band?.let(onSave) }, enabled = band != null)
    val delete = onDelete?.let { GlasmioAlertButtonSpec(stringResource(R.string.eq_remove_filter), it, GlasmioAlertButtonRole.Destructive) }
    GlasmioAlertDialog(
        title = stringResource(if (original == null) R.string.eq_add_filter else R.string.eq_edit_filter),
        onDismissRequest = onDismiss,
        buttons = listOfNotNull(save, delete, close),
        buttonLayout = if (delete == null) GlasmioAlertButtonLayout.SideBySide else GlasmioAlertButtonLayout.Stacked,
    ) {
        GlasmioMenu(
            expanded = choosingType,
            onExpandedChange = { choosingType = it },
            itemCount = EqualizerFilter.entries.size,
            anchor = { open ->
                GlasmioListRow(title = stringResource(R.string.eq_filter_type), detail = stringResource(filter.label), onClick = open)
            },
            content = { _, closeMenu ->
                EqualizerFilter.entries.forEach { type ->
                    MenuAction(type.label, closeMenu) { filter = type }
                }
            },
        )
        FilterField(R.string.eq_frequency, frequency, { frequency = it }, KeyboardType.Decimal)
        if (filter.usesGain) FilterField(R.string.eq_gain, gain, { gain = it }, KeyboardType.Text)
        FilterField(R.string.eq_quality, quality, { quality = it }, KeyboardType.Decimal)
        GlasmioSwitchPreference(
            title = { PlayerText(stringResource(R.string.eq_filter_enabled)) },
            checked = enabled,
            onCheckedChange = { enabled = it },
        )
        if (band == null) EqualizerNote(stringResource(R.string.eq_filter_ranges))
    }
}

@Composable
private fun FilterField(title: Int, value: String, onChange: (String) -> Unit, keyboard: KeyboardType) {
    val label = stringResource(title)
    PlayerText(label, modifier = Modifier.padding(start = 16.dp), style = GlasmioTheme.typography.bodySmall)
    GlasmioTextField(
        value = value,
        onValueChange = { onChange(it.take(16)) },
        modifier = Modifier.semantics { contentDescription = label },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
}

@Composable
private fun EqualizerNameDialog(title: Int, initial: String, onClose: () -> Unit, onSave: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(initial) }
    GlasmioAlertDialog(
        title = stringResource(title),
        onDismissRequest = onClose,
        buttons = listOf(
            GlasmioAlertButtonSpec(stringResource(R.string.cancel), onClose, GlasmioAlertButtonRole.Cancel),
            GlasmioAlertButtonSpec(stringResource(R.string.save), { onSave(value.trim()) }, enabled = value.isNotBlank()),
        ),
    ) {
        GlasmioTextField(value, { value = it.take(MaxEqualizerPresetName) }, placeholder = stringResource(R.string.name))
    }
}

@Composable
private fun EqualizerResponsePane(profile: EqualizerProfile, sampleRate: Int) {
    val response by produceState<EqualizerResponse?>(null, profile, sampleRate) {
        value = withContext(Dispatchers.Default) { equalizerResponse(profile, sampleRate) }
    }
    val model = response
    if (model == null) {
        GlasmioProgressIndicator(Modifier.padding(16.dp))
        return
    }
    GlasmioGroupedList {
        GlasmioListRow(stringResource(R.string.eq_sample_rate), detail = hz(sampleRate.toDouble()), showTopSeparator = false)
        GlasmioListRow(stringResource(R.string.eq_effective_preamp), detail = db(model.effectivePreampDb))
        GlasmioListRow(stringResource(R.string.eq_peak), detail = db(model.peakGainDb))
    }
    if (model.unsupportedBands > 0) EqualizerNote(stringResource(R.string.eq_unavailable_bands, model.unsupportedBands))
    EqualizerGraph(model)
}

@Composable
private fun EqualizerGraph(response: EqualizerResponse) {
    val points = response.points
    val start = points.first().frequencyHz
    val end = points.last().frequencyHz
    val gridFrequencies = listOf(20, 100, 1_000, 10_000, 20_000).filter { it.toDouble() in start..end }
    val accent = GlasmioTheme.colors.accent
    val grid = GlasmioTheme.colors.secondaryContent.copy(alpha = 0.28f)
    val graphLabel = stringResource(R.string.eq_response)
    val top = maxOf(12.0, points.maxOf { it.gainDb })
    val bottom = minOf(-24.0, points.minOf { it.gainDb }.coerceAtLeast(-48.0))
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(db(top), style = GlasmioTheme.typography.labelMedium)
            PlayerText(db(bottom), style = GlasmioTheme.typography.labelMedium)
        }
        Canvas(Modifier.fillMaxWidth().height(150.dp).semantics { contentDescription = graphLabel }) {
            fun x(frequency: Double) = (ln(frequency / start) / ln(end / start)).toFloat() * size.width
            fun y(gain: Double) = ((top - gain.coerceIn(bottom, top)) / (top - bottom)).toFloat() * size.height
            for (frequency in gridFrequencies) drawLine(grid, Offset(x(frequency.toDouble()), 0f), Offset(x(frequency.toDouble()), size.height))
            drawLine(grid, Offset(0f, y(0.0)), Offset(size.width, y(0.0)))
            val path = Path().apply {
                moveTo(x(start), y(points.first().gainDb))
                for (point in points.drop(1)) lineTo(x(point.frequencyHz), y(point.gainDb))
            }
            drawPath(path, color = accent, style = Stroke(2.dp.toPx()))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(hz(start), style = GlasmioTheme.typography.labelMedium)
            PlayerText(hz(end), style = GlasmioTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun EqualizerNote(text: String) {
    PlayerText(text, Modifier.padding(12.dp), color = GlasmioTheme.colors.secondaryContent, style = GlasmioTheme.typography.bodySmall)
}

@Composable private fun db(value: Double) = stringResource(R.string.eq_db, value)
@Composable private fun hz(value: Double) = stringResource(R.string.eq_hz, value)

private val EqualizerMode.label get() = when (this) {
    EqualizerMode.GRAPHIC -> R.string.eq_graphic
    EqualizerMode.PARAMETRIC -> R.string.eq_parametric
}

private val EqualizerFilter.label get() = when (this) {
    EqualizerFilter.PEAKING -> R.string.eq_peaking
    EqualizerFilter.LOW_SHELF -> R.string.eq_low_shelf
    EqualizerFilter.HIGH_SHELF -> R.string.eq_high_shelf
    EqualizerFilter.LOW_PASS -> R.string.eq_low_pass
    EqualizerFilter.HIGH_PASS -> R.string.eq_high_pass
    EqualizerFilter.BAND_PASS -> R.string.eq_band_pass
    EqualizerFilter.NOTCH -> R.string.eq_notch
    EqualizerFilter.ALL_PASS -> R.string.eq_all_pass
}
