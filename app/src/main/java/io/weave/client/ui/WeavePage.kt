package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The margins every full page leaves around its content. */
internal val WeavePagePadding = PaddingValues(
    start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 8.dp, bottom = 24.dp,
)

/** A [WeaveToolScreen] whose content is one scrolling column. */
@Composable
internal fun WeavePage(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    secure: Boolean = false,
    translateTitle: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) = WeaveToolScreen(
    title = title, subtitle = subtitle, onDismiss = onDismiss, secure = secure,
    translateTitle = translateTitle, translateSubtitle = false, actions = actions,
) {
    Column(
        modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(WeavePagePadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}
