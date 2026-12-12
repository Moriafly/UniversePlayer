package com.moriafly.universeplayer.ui.screen.queuemanager

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.playback.queue.NamedPlaybackQueue
import com.moriafly.universeplayer.data.playback.queue.ResolvedPlaybackQueue
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.DialogOption
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.playbackTime
import com.moriafly.universeplayer.ui.screen.settings.QueuePage
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
internal fun QueueManagerScreen(service: PlaybackService, onDismiss: () -> Unit) {
    var page by rememberSaveable { mutableStateOf<QueuePage>(QueuePage.Queues) }
    QueueManager(
        page = page,
        service = service,
        onOpen = { page = it },
        onBack = { if (page == QueuePage.Queues) onDismiss() else page = QueuePage.Queues },
        onSwitched = onDismiss,
    ) { close, content ->
        ChoiceDialog(page.title, close, content)
    }
}

@Composable
internal fun QueueManager(
    page: QueuePage,
    service: PlaybackService?,
    onOpen: (QueuePage) -> Unit,
    onBack: () -> Unit,
    onSwitched: () -> Unit = {},
    layout: @Composable (close: () -> Unit, content: LazyListScope.() -> Unit) -> Unit,
) {
    if (service == null) {
        layout(onBack) {
            item { GlasmioProgressIndicator(Modifier.padding(16.dp)) }
        }
    } else {
        val catalog by service.queueCatalog.collectAsStateWithLifecycle()
        if (page == QueuePage.Queues) {
            val activeQueue by service.queue.collectAsStateWithLifecycle()
            val scope = rememberCoroutineScope()
            var naming by rememberSaveable { mutableStateOf(false) }
            var working by remember { mutableStateOf(false) }
            var operationFailed by remember { mutableStateOf(false) }

            layout(onBack) {
                item {
                    GlasmioListRow(
                        title = stringResource(R.string.session_queue),
                        detail = if (catalog.activeId == null) stringResource(R.string.current_queue) else null,
                        onClick = { onOpen(QueuePage.Preview(null)) },
                    )
                }
                items(catalog.named, key = { it.id.toString() }) { queue ->
                    GlasmioListRow(
                        title = queue.name,
                        detail = if (queue.id == catalog.activeId) stringResource(R.string.current_queue) else null,
                        onClick = { onOpen(QueuePage.Preview(queue.id)) },
                    )
                }
                if (activeQueue.current != null) {
                    DialogOption(R.string.save_current_queue) {
                        operationFailed = false
                        naming = true
                    }
                }
            }
            if (naming) {
                QueueNameDialog(
                    title = R.string.save_current_queue,
                    onDismiss = { if (!working) naming = false },
                    working = working,
                    failed = operationFailed,
                ) { name ->
                    working = true
                    scope.launch {
                        operationFailed = !service.saveCurrentAsQueue(name)
                        working = false
                        if (!operationFailed) naming = false
                    }
                }
            }
        } else if (page is QueuePage.Preview) {
            val named = catalog.named.firstOrNull { it.id == page.id }
            if (catalog.contains(page.id)) {
                SavedQueuePreview(
                    service = service,
                    id = page.id,
                    named = named,
                    active = catalog.activeId == page.id,
                    onBack = onBack,
                    onSwitched = onSwitched,
                    layout = layout,
                )
            } else {
                LaunchedEffect(page) { onBack() }
            }
        }
    }
}

@Composable
internal fun QueueNameDialog(
    title: Int,
    onDismiss: () -> Unit,
    initialName: String = "",
    working: Boolean = false,
    failed: Boolean = false,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    GlasmioAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(title),
        message = if (failed) stringResource(R.string.operation_failed) else null,
        buttons = listOf(
            GlasmioAlertButtonSpec(
                stringResource(R.string.cancel), onDismiss, GlasmioAlertButtonRole.Cancel, enabled = !working,
            ),
            GlasmioAlertButtonSpec(
                stringResource(R.string.save), { onConfirm(name.trim()) }, enabled = name.isNotBlank() && !working,
            ),
        ),
    ) {
        GlasmioTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = stringResource(R.string.name),
            enabled = !working,
        )
    }
}

@Composable
private fun SavedQueuePreview(
    service: PlaybackService,
    id: UUID?,
    named: NamedPlaybackQueue?,
    active: Boolean,
    onBack: () -> Unit,
    onSwitched: () -> Unit,
    layout: @Composable (close: () -> Unit, content: LazyListScope.() -> Unit) -> Unit,
) {
    val activeQueue by service.queue.collectAsStateWithLifecycle()
    val preview by produceState<ResolvedPlaybackQueue?>(null, service, id, if (active) activeQueue else null) {
        value = service.previewQueue(id)
    }
    val scope = rememberCoroutineScope()
    var naming by rememberSaveable { mutableStateOf(false) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val switch: (Boolean) -> Unit = { play ->
        working = true
        scope.launch {
            failed = !service.switchSavedQueue(id, autoplay = play)
            working = false
            if (!failed) onSwitched()
        }
    }
    val value = preview
    layout({ if (!working) onBack() }) {
        item {
            val count = value?.queue?.entries?.size
            GlasmioListRow(
                title = named?.name ?: stringResource(R.string.session_queue),
                subtitle = count?.let { pluralStringResource(R.plurals.song_count, it, it) },
                detail = if (active) stringResource(R.string.current_queue) else null,
                showDisclosure = false,
            )
        }
        if (value == null) {
            item { GlasmioProgressIndicator(Modifier.padding(10.dp)) }
        } else {
            val queue = value.queue
            if (value.missingCount > 0) item {
                PlayerText(
                    pluralStringResource(R.plurals.queue_missing_tracks, value.missingCount, value.missingCount),
                    color = GlasmioTheme.colors.secondaryContent,
                    modifier = Modifier.padding(12.dp),
                )
            }
            if (failed) item {
                PlayerText(
                    stringResource(R.string.operation_failed),
                    color = GlasmioTheme.colors.destructive,
                    modifier = Modifier.padding(12.dp),
                )
            }
            if (!active) item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlasmioButton(
                        onClick = { switch(false) },
                        enabled = !working && (queue.current != null || value.missingCount == 0),
                        modifier = Modifier.weight(1f),
                    ) { PlayerText(stringResource(R.string.switch_queue)) }
                    GlasmioButton(
                        onClick = { switch(true) },
                        enabled = !working && queue.current != null,
                        modifier = Modifier.weight(1f),
                    ) { PlayerText(stringResource(R.string.play_queue)) }
                }
            }
            if (named != null && !working) {
                DialogOption(R.string.rename) { naming = true }
                DialogOption(R.string.delete_saved_queue) { confirmingDelete = true }
            }
            items(queue.entries, key = { it.key }) { entry ->
                GlasmioListRow(
                    title = entry.song.title,
                    subtitle = entry.song.artist.takeIf(String::isNotBlank),
                    detail = if (entry.key == queue.current?.key) playbackTime(value.positionMillis) else null,
                    leading = { Cover(entry.song, Modifier.size(38.dp), pixels = 144, radius = 8.dp) },
                    showDisclosure = false,
                )
            }
        }
    }
    if (naming && named != null) {
        QueueNameDialog(R.string.rename, onDismiss = { naming = false }, initialName = named.name) { name ->
            service.renameSavedQueue(named.id, name)
            naming = false
        }
    }
    if (confirmingDelete && named != null) {
        GlasmioAlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = stringResource(R.string.delete_saved_queue),
            message = stringResource(if (active) R.string.delete_active_queue_prompt else R.string.delete_queue_prompt, named.name),
            buttons = listOf(
                GlasmioAlertButtonSpec(
                    stringResource(R.string.cancel), { confirmingDelete = false }, GlasmioAlertButtonRole.Cancel,
                ),
                GlasmioAlertButtonSpec(
                    stringResource(R.string.delete_saved_queue),
                    {
                        confirmingDelete = false
                        working = true
                        scope.launch {
                            failed = !service.deleteSavedQueue(named.id)
                            working = false
                            if (!failed) onBack()
                        }
                    },
                    GlasmioAlertButtonRole.Destructive,
                ),
            ),
        )
    }
}
