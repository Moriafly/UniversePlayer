package com.moriafly.universeplayer.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.scaffold.GlasmioPinnedListPage

@Composable
internal fun ScreenList(
    title: String,
    listState: LazyListState,
    bottomPadding: Dp,
    onNavigateBack: (() -> Unit)? = null,
    showsLargeTitle: Boolean = true,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    GlasmioPinnedListPage(
        title = title,
        listState = listState,
        bottomPadding = bottomPadding,
        // 标题和列表行各自处理内容边距，页面让 Glasmio 管理系统安全区
        horizontalContentPadding = 0.dp,
        largeTitleHorizontalPadding = IosPageHorizontalPadding,
        showsLargeTitle = showsLargeTitle,
        verticalArrangement = verticalArrangement,
        onNavigateBack = onNavigateBack,
        navigateBackContentDescription = stringResource(R.string.back),
        actions = actions,
        content = content,
    )
}
