package io.weave.client.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun isTelevision() = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK ==
    Configuration.UI_MODE_TYPE_TELEVISION

@Composable
internal fun TelevisionNavigation(
    destinations: List<Destination>, selected: Destination,
    content: FocusRequester? = null, onSelect: (Destination) -> Unit,
) {
    val focus = remember(destinations) { destinations.associateWith { FocusRequester() } }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(WeaveUiTokens.radiusSheet)
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current.inputMode
    LaunchedEffect(focus, inputMode) {
        if (inputMode == androidx.compose.ui.input.InputMode.Keyboard) {
            withFrameNanos { }
            focus[selected]?.requestFocus()
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 18.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
        destinations.forEach { item ->
            var focused by remember(item) { mutableStateOf(false) }
            val active = item == selected
            val background = when {
                focused -> colors.primary
                active -> colors.primaryContainer
                else -> colors.surfaceContainer
            }
            val ink = when {
                focused -> colors.onPrimary
                active -> colors.onPrimaryContainer
                else -> colors.onSurface
            }
            Row(Modifier.weight(1f, fill = false).testTag("navigation-tab-${item.name}")
                .focusRequester(focus.getValue(item))
                .focusProperties { if (content != null) up = content }
                .onFocusChanged { focused = it.isFocused }
                .clip(shape).background(background)
                .then(if (focused) Modifier.border(2.dp, colors.onSurface, shape) else Modifier)
                .selectable(active, role = Role.Tab) { onSelect(item) }
                .padding(horizontal = 22.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(item.icon, null, tint = ink, modifier = Modifier.size(23.dp))
                Text(localizedContentDescription(item.label), translate = false, color = ink,
                    style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        }
    }
}

/** The existing touch surfaces remain visually unchanged unless a remote has given one focus. */
@Composable
internal fun Modifier.televisionContent(requester: FocusRequester?): Modifier {
    if (requester == null) return this
    val ink = MaterialTheme.colorScheme.primary
    var parent by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var target by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    return focusRequester(requester).onGloballyPositioned { parent = it }
        .onFocusedBoundsChanged { target = it }.drawWithContent {
            drawContent()
            val root = parent ?: return@drawWithContent
            val element = target ?: return@drawWithContent
            if (!root.isAttached || !element.isAttached) return@drawWithContent
            val rect = root.localBoundingBoxOf(element)
            if (rect.isEmpty || rect.height > size.height * 0.9f) return@drawWithContent
            drawRoundRect(ink, rect.topLeft, rect.size, CornerRadius(14.dp.toPx()), style = Stroke(2.dp.toPx()))
        }
}
