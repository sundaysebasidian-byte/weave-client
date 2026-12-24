package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun libraryWidthAtFontScale(): Dp {
    val pixels = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { minOf(pixels.toDp(), WeaveUiTokens.contentMaxWidth) / fontScale }
}

@Composable
internal fun LibrarySearchField(
    label: String,
    tag: String,
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    horizontalPadding: Dp = WeaveUiTokens.screenHorizontal,
    endPadding: Dp = horizontalPadding,
    /** The field was opened by a tap on a search button, so typing can start at once. */
    autoFocus: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val placeholder = rememberAppOwnedCopy()(label)
    val tv = isTelevision()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var editing by remember(tv) { mutableStateOf(false) }
    if (tv) androidx.compose.runtime.LaunchedEffect(editing) {
        if (editing) {
            androidx.compose.runtime.withFrameNanos { }
            keyboard?.show()
        }
    }
    var focused by remember { mutableStateOf(false) }
    val requester = remember { androidx.compose.ui.focus.FocusRequester() }
    if (autoFocus && !tv) androidx.compose.runtime.LaunchedEffect(Unit) { requester.requestFocus() }
    val graphite = isGraphite()
    val container by androidx.compose.animation.animateColorAsState(
        if (focused) scheme.surface else if (graphite) Graphite.raised else scheme.surfaceVariant,
        WeaveMotion.quick(),
        label = "library-search",
    )
    val edge by androidx.compose.animation.animateColorAsState(
        if (focused) scheme.primary.copy(alpha = if (graphite) 0.30f else 0.42f) else Color.Transparent,
        WeaveMotion.quick(),
        label = "library-search-edge",
    )
    androidx.compose.foundation.text.BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        readOnly = tv && !editing,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            if (tv) editing = false
            onSearch()
        }),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface, fontSize = 16.sp),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(scheme.primary),
        modifier = Modifier
            .padding(start = horizontalPadding, end = endPadding)
            .fillMaxWidth()
            .then(if (autoFocus) Modifier.focusRequester(requester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                if (!focused) editing = false
            }
            .then(if (!tv) Modifier else Modifier.onPreviewKeyEvent { event ->
                when (event.key) {
                    Key.DirectionCenter, Key.Enter -> {
                        if (event.type == KeyEventType.KeyUp) {
                            if (editing) keyboard?.show() else editing = true
                        }
                        true
                    }
                    Key.DirectionDown, Key.DirectionUp -> {
                        if (event.type == KeyEventType.KeyDown) {
                            editing = false
                            keyboard?.hide()
                            val direction = if (event.key == Key.DirectionDown) androidx.compose.ui.focus.FocusDirection.Down
                                else androidx.compose.ui.focus.FocusDirection.Up
                            focusManager.moveFocus(direction)
                        }
                        true
                    }
                    else -> false
                }
            })
            .semantics { contentDescription = placeholder }
            .testTag(tag),
        decorationBox = { inner ->
            Row(
                modifier = Modifier
                    .heightIn(min = WeaveUiTokens.minTouchTarget)
                    .clip(CircleShape)
                    .background(container)
                    // Graphite keeps a lit top edge on the pill so it reads as glass, not a hole.
                    .then(if (graphite) Modifier.border(0.5.dp, graphiteRim(top = 0.12f, bottom = 0.03f), CircleShape) else Modifier)
                    .border(1.dp, edge, CircleShape)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(placeholder, color = scheme.onSurfaceVariant, fontSize = 16.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, translate = false)
                    }
                    inner()
                }
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(WeaveUiTokens.minTouchTarget).testTag("$tag-clear")) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = localizedContentDescription("清除搜索"),
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        },
    )
}

/** Both lists keep their main actions on the first line. Measure the translated pill before placing it. */
@Composable
internal fun LibraryHeader(
    title: String,
    modifier: Modifier = Modifier,
    pill: @Composable () -> Unit = {},
    actions: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier.padding(start = 24.dp, end = WeaveUiTokens.screenHorizontal - WeaveUiTokens.headerActionSlack),
        content = {
            // A long title beside the buttons gets smaller; it must never break inside a word.
            val large = LocalDensity.current.fontScale >= 1.5f
            androidx.compose.material3.Text(
                rememberAppOwnedCopy()(title),
                style = if (large) MaterialTheme.typography.titleLarge
                    else MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Medium),
                maxLines = if (large) Int.MAX_VALUE else 1,
                autoSize = if (large) null else androidx.compose.foundation.text.TextAutoSize.StepBased(
                    minFontSize = 20.sp, maxFontSize = MaterialTheme.typography.displaySmall.fontSize, stepSize = 1.sp,
                ),
                modifier = Modifier.semantics { heading() },
            )
            Box { pill() }
            Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) { actions() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val gap = 10.dp.roundToPx()
        val buttons = measurables[2].measure(loose)
        val heading = measurables[0].measure(loose.copy(maxWidth = (width - buttons.width - gap).coerceAtLeast(0)))
        val badge = measurables[1].measure(loose)
        val inline = heading.width + gap * 2 + badge.width + buttons.width <= width
        val first = maxOf(heading.height, buttons.height, if (inline) badge.height else 0)
        layout(width, first + if (inline) 0 else badge.height) {
            heading.placeRelative(0, (first - heading.height) / 2)
            buttons.placeRelative(width - buttons.width, (first - buttons.height) / 2)
            if (inline) badge.placeRelative(width - buttons.width - gap - badge.width, (first - badge.height) / 2)
            else badge.placeRelative(0, first)
        }
    }
}
