package com.moriafly.universeplayer.ui.component

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar

@Composable
internal fun ChoiceDialog(title: Int, onDismiss: () -> Unit, body: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val label = stringResource(title)
    GlasmioBottomSheet(
        onDismissRequest = onDismiss,
        title = label,
        fitContent = true,
        topBar = {
            GlasmioSheetTopToolbar(label, actions = { PlayerIcon(R.drawable.ic_down, R.string.close, onDismiss) })
        },
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 460.dp),
            contentPadding = PaddingValues(12.dp),
            content = body,
        )
    }
}

internal fun androidx.compose.foundation.lazy.LazyListScope.DialogOption(title: Int, onClick: () -> Unit) {
    item { GlasmioListRow(title = stringResource(title), onClick = onClick, showDisclosure = false) }
}
