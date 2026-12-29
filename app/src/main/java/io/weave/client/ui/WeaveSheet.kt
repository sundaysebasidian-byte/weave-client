package io.weave.client.ui

import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SheetValue
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** A short list of options, raised from the bottom edge. Swiping down or tapping outside closes it. */
@Composable
internal fun WeaveSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    translateTitle: Boolean = true,
    /** Blocks screenshots; the sheet is its own window and does not inherit the activity flag. */
    secure: Boolean = false,
    /** While work runs, a swipe, a tap outside or Back must not take the sheet away. */
    locked: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) = SheetFrame(onDismissRequest, modifier, if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit, locked) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 14.dp, bottom = 18.dp),
    ) {
        if (title != null) {
            Text(
                title, style = MaterialTheme.typography.titleLarge, translate = translateTitle,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp).semantics { heading() },
            )
        }
        content()
    }
}

/**
 * Choices and fields that are confirmed together. It takes the same parts as [WeaveDialog]; the
 * actions stay above the keyboard while the body scrolls. Questions keep using the dialog.
 */
@Composable
internal fun WeaveFormSheet(
    onDismissRequest: () -> Unit,
    text: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    confirmButton: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    locked: Boolean = false,
) = SheetFrame(onDismissRequest, modifier, properties.securePolicy, locked, properties.dismissOnBackPress) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // A phone on its side with the keyboard open: the field being edited needs the title's room.
        val cramped = maxHeight < 240.dp
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = if (cramped) 4.dp else 18.dp)) {
            if (title != null && !cramped) {
                Box(Modifier.padding(top = 8.dp, bottom = 16.dp).semantics { heading() }) {
                    ProvideTextStyle(MaterialTheme.typography.titleLarge) { title() }
                }
            }
            Box(Modifier.weight(1f, fill = false)) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
                }
            }
            if (confirmButton != null || dismissButton != null) {
                SheetActions(Modifier.padding(top = if (cramped) 4.dp else 18.dp), dismissButton ?: {}, confirmButton ?: {})
            }
        }
    }
}

/** The way out keeps its own width and the action takes the rest; when that is too tight they stack. */
@Composable
private fun SheetActions(modifier: Modifier, dismiss: @Composable () -> Unit, confirm: @Composable () -> Unit) {
    Layout(contents = listOf(dismiss, confirm), modifier = modifier.fillMaxWidth()) { (outs, actions), constraints ->
        val width = constraints.maxWidth
        val gap = 12.dp.roundToPx()
        val out = outs.firstOrNull()
        val action = actions.firstOrNull()
        val beside = out?.maxIntrinsicWidth(constraints.maxHeight) ?: 0
        val rest = width - beside - if (beside > 0) gap else 0
        val stacked = out != null && action != null &&
            (beside > width * 0.45f || action.maxIntrinsicWidth(constraints.maxHeight) > rest)
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val outPart = out?.measure(if (stacked || action == null) loose.copy(minWidth = width) else loose)
        val actionPart = action?.measure(loose.copy(minWidth = if (stacked) width else rest, maxWidth = if (stacked) width else rest))
        val outHeight = outPart?.height ?: 0
        val actionHeight = actionPart?.height ?: 0
        layout(width, if (stacked) outHeight + actionHeight else maxOf(outHeight, actionHeight)) {
            if (stacked) {
                actionPart?.placeRelative(0, 0)
                outPart?.placeRelative(0, actionHeight)
            } else {
                val height = maxOf(outHeight, actionHeight)
                outPart?.placeRelative(0, (height - outHeight) / 2)
                actionPart?.placeRelative(width - actionPart.width, (height - actionHeight) / 2)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SheetFrame(
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    securePolicy: SecureFlagPolicy,
    locked: Boolean,
    dismissOnBackPress: Boolean = true,
    showGrip: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val held by rememberUpdatedState(locked)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        properties = ModalBottomSheetProperties(
            securePolicy = securePolicy, shouldDismissOnBackPress = dismissOnBackPress && !locked,
        ),
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !held },
        ),
        shape = RoundedCornerShape(topStart = WeaveUiTokens.radiusSheet, topEnd = WeaveUiTokens.radiusSheet),
        containerColor = if (isGraphite()) Graphite.floating else scheme.surface,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.38f),
        dragHandle = if (showGrip) ({ SheetGrip(scheme.outline) }) else null,
        content = content,
    )
}

@Composable
internal fun SheetGrip(color: Color) {
    Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = 36.dp, height = 4.dp).background(color.copy(alpha = 0.35f), CircleShape))
    }
}
