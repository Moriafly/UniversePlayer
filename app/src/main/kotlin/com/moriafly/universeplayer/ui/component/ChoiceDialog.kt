package com.moriafly.universeplayer.ui.component

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdge
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.LocalGlasmioSheetContentPadding

@Composable
internal fun ChoiceDialog(
    title: Int,
    onDismiss: () -> Unit,
    body: LazyListScope.() -> Unit,
) {
    val label = stringResource(title)
    val listState = rememberLazyListState()
    GlasmioBottomSheet(
        onDismissRequest = onDismiss,
        title = label,
        fitContent = true,
        topBarBlurProgress = rememberGlasmioHeaderScrollEdge(listState),
        topBar = {
            GlasmioSheetTopToolbar(label, actions = { PlayerIcon(R.drawable.ic_down, R.string.close, onDismiss) })
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
            state = listState,
            contentPadding = sheetContentPadding(horizontal = 12.dp),
            content = body,
        )
    }
}

@Composable
internal fun sheetContentPadding(
    horizontal: Dp,
    top: Dp = 12.dp,
    bottom: Dp = 12.dp,
): PaddingValues {
    val insets = LocalGlasmioSheetContentPadding.current
    return PaddingValues(
        start = horizontal,
        end = horizontal,
        top = insets.calculateTopPadding() + top,
        bottom = insets.calculateBottomPadding() + bottom,
    )
}

internal fun LazyListScope.DialogOption(title: Int, onClick: () -> Unit) {
    item { GlasmioListRow(title = stringResource(title), onClick = onClick, showDisclosure = false) }
}
