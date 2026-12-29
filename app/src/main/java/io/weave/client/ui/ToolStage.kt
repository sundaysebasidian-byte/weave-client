package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.weave.client.R

/** The page already consumes IME and navigation insets. Only the plot and readings scroll. */
@Composable
internal fun ColumnScope.ToolStage(
    bar: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
        val space = maxHeight
        Column(
            Modifier.widthIn(max = WeaveUiTokens.dockMaxWidth).fillMaxWidth()
                .verticalScroll(rememberScrollState()).heightIn(min = space).padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            content = content,
        )
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = WeaveUiTokens.dockMaxWidth)) { bar() }
    }
}

@Composable
internal fun ToolCapsule(
    target: String, parameter: String, action: String, icon: ImageVector,
    tag: String, open: () -> Unit, enabled: Boolean = true, run: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val button = WeaveUiTokens.capsuleButton
    val edit = stringResource(R.string.tool_parameters)
    Surface(shape = CircleShape, color = scheme.surface,
        modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.capsuleHeight)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun Modifier.editable(part: String, value: String): Modifier = testTag("$tag-$part")
                .semantics { contentDescription = "$edit, $value" }
                .clickable(role = Role.Button, onClick = open)
                .heightIn(min = button)
            Box(Modifier.weight(1f).editable("options", target).padding(start = 12.dp), Alignment.CenterStart) {
                Text(target, translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium, style = MaterialTheme.typography.titleSmall)
            }
            Box(Modifier.widthIn(min = button, max = 116.dp).editable("parameter", parameter), Alignment.Center) {
                Box(Modifier.background(if (isGraphite()) Graphite.raised else scheme.surfaceVariant, CircleShape)
                    .heightIn(min = 36.dp).padding(horizontal = 12.dp), Alignment.Center) {
                    Text(parameter, translate = false, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = readingDirection(parameter)))
                }
            }
            Box(Modifier.size(button).clip(CircleShape).background(if (enabled) scheme.primary else scheme.surfaceVariant)
                .testTag("$tag-run").clickable(enabled = enabled, role = Role.Button, onClick = run), Alignment.Center) {
                Icon(icon, action, Modifier.size(WeaveUiTokens.iconSize),
                    tint = if (enabled) scheme.onPrimary else scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ColumnScope.ToolControls(
    target: String, parameter: String, running: Boolean, ready: Boolean, note: String,
    start: String, stop: String, onStart: () -> Unit, onStop: () -> Unit,
    inputs: @Composable ColumnScope.(go: () -> Unit) -> Unit,
    tag: String = "measure", enabled: Boolean = true, reviewFirst: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var reviewed by rememberSaveable { mutableStateOf(false) }
    val action = if (running) stop else start
    val go = {
        if (enabled && ready && !running) {
            open = false
            reviewed = true
            onStart()
        }
    }
    ToolStage(bar = {
        ToolCapsule(target, parameter, action, if (running) WeaveIcons.Stop else WeaveIcons.Start,
            tag, open = { open = true }, enabled = enabled) {
            when {
                running -> onStop()
                !ready || reviewFirst && !reviewed -> open = true
                else -> go()
            }
        }
    }, content = content)
    if (open) WeaveFormSheet(
        onDismissRequest = { open = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.tool_parameters), translate = false) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("$tag-inputs"),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (note.isNotBlank()) Text(note, translate = false, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("$tag-note"))
                inputs(go)
            }
        },
        confirmButton = {
            Button(onClick = {
                if (running) {
                    open = false
                    onStop()
                } else go()
            },
                enabled = enabled && (running || ready), modifier = Modifier.testTag("$tag-confirm")) {
                Text(action, translate = false)
            }
        },
    )
}

@Composable
internal fun ToolNumber(value: String, modifier: Modifier = Modifier, size: Int = 46, numeric: Boolean = true) {
    androidx.compose.material3.Text(
        value, modifier = modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.displaySmall.merge(TabularNumbers)
            .copy(textDirection = if (numeric) TextDirection.Ltr else TextDirection.Content),
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium, letterSpacing = (-0.8).sp,
        textAlign = TextAlign.Center, lineHeight = (size + 6).sp,
        maxLines = if (numeric) 1 else 2, autoSize = TextAutoSize.StepBased(12.sp, size.sp, 1.sp),
    )
}

@Composable
internal fun ToolCaption(value: String, modifier: Modifier = Modifier) {
    Text(value, modifier.fillMaxWidth().padding(horizontal = 12.dp), translate = false,
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        fontSize = 13.sp, lineHeight = 20.sp)
}
