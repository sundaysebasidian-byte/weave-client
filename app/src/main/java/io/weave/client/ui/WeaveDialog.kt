package io.weave.client.ui

import androidx.compose.foundation.border
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** Keep fixed headers and footers from consuming the body on short or large-type windows. */
@Composable
internal fun useCompactDialogChrome(): Boolean {
    val height = LocalConfiguration.current.screenHeightDp
    return height < 480 || (height < 640 && LocalDensity.current.fontScale >= 1.5f)
}

/** Allows an opted-in picker to put its actions inside a cramped viewport. */
internal val LocalWeaveDialogTightViewport = staticCompositionLocalOf { false }

/** App content only. Keep Material's modal window, focus management, bounded body and wrapping
 * action row; native permission, document and install activities never go through this surface. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WeaveDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: @Composable () -> Unit,
    properties: DialogProperties = DialogProperties(),
    adaptiveViewport: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val graphite = isGraphite()
    val shape = RoundedCornerShape(WeaveUiTokens.panelRadius + 2.dp)
    // A short settle as the dialog appears: it rises from slightly smaller instead of popping in.
    // It grows out of the touch that opened it, when there was one.
    val appear = remember { Animatable(0f) }
    val touch = remember { WeaveTouch.recent() }
    val origin = remember { floatArrayOf(0f, 0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 420f)) }
    val dialogModifier = modifier
            .onGloballyPositioned {
                val p = it.positionOnScreen()
                origin[0] = p.x
                origin[1] = p.y
            }
            .graphicsLayer {
                val p = appear.value
                alpha = p.coerceIn(0f, 1f)
                val scale = 0.82f + 0.18f * p
                scaleX = scale
                scaleY = scale
                transformOrigin = touch?.let {
                    androidx.compose.ui.graphics.TransformOrigin(
                        ((it.x - origin[0]) / size.width).coerceIn(-0.2f, 1.2f),
                        ((it.y - origin[1]) / size.height).coerceIn(-0.6f, 1.6f),
                    )
                } ?: androidx.compose.ui.graphics.TransformOrigin.Center
                if (touch == null) translationY = (1f - p) * 12.dp.toPx()
            }
            .recordWeaveTouches()
            .border(WeaveUiTokens.panelBorderWidth, weaveRimBrush(), shape)
    val titleContent: (@Composable () -> Unit)? = if (title == null && icon == null) null else {
            {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().semantics { heading() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        icon?.invoke()
                        if (title != null) {
                            Box(Modifier.weight(1f)) {
                                ProvideTextStyle(MaterialTheme.typography.titleLarge) { title() }
                            }
                        }
                    }
                }
            }
        }
    val surfaceColor = if (graphite) Graphite.floating else colors.surface
    // Keep one window and the same body composition as the keyboard resizes it.
    BasicAlertDialog(onDismissRequest = onDismissRequest, modifier = dialogModifier, properties = properties) {
        Surface(shape = shape, color = surfaceColor) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // A picker that opted in puts its actions inside the body when nothing else fits.
                val tight = adaptiveViewport && maxHeight < 176.dp
                // On a short screen with the keyboard open the title gives its room to the field
                // being edited; otherwise the header and actions alone would fill the window.
                val cramped = tight || !adaptiveViewport && maxHeight < 240.dp
                Column(
                    Modifier.fillMaxWidth().padding(
                        horizontal = if (tight) 12.dp else if (cramped) 18.dp else 24.dp,
                        vertical = if (tight) 4.dp else if (cramped) 10.dp else 24.dp,
                    ),
                ) {
                    if (!cramped && titleContent != null) {
                        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                            titleContent()
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    Box(Modifier.weight(1f, fill = false)) {
                        CompositionLocalProvider(
                            LocalWeaveDialogTightViewport provides tight,
                            LocalContentColor provides colors.onSurfaceVariant,
                        ) {
                            ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
                        }
                    }
                    if (!tight) {
                        Spacer(Modifier.height(if (cramped) 4.dp else 24.dp))
                        CompositionLocalProvider(LocalContentColor provides colors.primary) {
                            ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                                FlowRow(
                                    Modifier.align(Alignment.End),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    verticalArrangement = Arrangement.spacedBy(if (cramped) 0.dp else 12.dp),
                                ) {
                                    dismissButton?.invoke()
                                    confirmButton()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
