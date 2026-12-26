package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.LocalWeavePalette
import io.weave.client.ui.theme.WeaveSectionTitle

@Composable
internal fun ScreenHeader(
    eyebrow: String,
    title: String,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = WeaveUiTokens.screenHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (eyebrow.isNotBlank()) {
                Text(
                    text = eyebrow,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        action?.invoke()
    }
}

@Composable
internal fun HeaderActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    /** The page's own main action: the same disc, filled. */
    emphasized: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(WeaveUiTokens.headerActionSize)
            .pressScale(interactionSource, pressedScale = 0.9f)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(WeaveUiTokens.headerActionDisc)
                .clip(CircleShape)
                .background(if (emphasized) scheme.primary else scheme.surface)
                // Light catches the top of the rim and fades into the outline below, like the dock.
                .border(WeaveUiTokens.panelBorderWidth, weaveRimBrush(), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                WeaveBusy(Modifier.size(18.dp), if (emphasized) scheme.onPrimary else scheme.primary)
            } else {
                Icon(
                    icon,
                    contentDescription = contentDescription,
                    tint = (if (emphasized) scheme.onPrimary else scheme.onSurfaceVariant)
                        .let { if (enabled) it else it.copy(alpha = 0.38f) },
                    modifier = Modifier.size(WeaveUiTokens.iconSize),
                )
            }
        }
    }
}

/**
 * Semantic status levels shared by the overview, notices and list rows. Only [POSITIVE] may be
 * used for a state the app has actually verified; an established tunnel alone is [PROGRESS].
 */
internal enum class WeaveStatusTone { NEUTRAL, PROGRESS, POSITIVE, CAUTION, CRITICAL }

/** Accent for dots, icons and progress. Body text stays on onSurface for legibility. */
@Composable
internal fun weaveToneColor(tone: WeaveStatusTone): Color = when (tone) {
    WeaveStatusTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    WeaveStatusTone.PROGRESS -> MaterialTheme.colorScheme.primary
    WeaveStatusTone.POSITIVE -> MaterialTheme.colorScheme.secondary
    WeaveStatusTone.CAUTION -> MaterialTheme.colorScheme.tertiary
    WeaveStatusTone.CRITICAL -> MaterialTheme.colorScheme.error
}

/**
 * A quiet tinted container derived from the active palette. Material's default tertiary/error
 * containers are not themed by Weave, so every theme mixes its own accent into its surface.
 */
@Composable
internal fun weaveToneContainer(tone: WeaveStatusTone): Color {
    val scheme = MaterialTheme.colorScheme
    val surface = scheme.surface
    // The accents are dark enough to read as text, so thinned on white they turn muddy. Light
    // containers mix a clear sibling of the same hue instead; ink-only paper has no hue to clear.
    val clear = LocalWeavePalette.current != WeavePalette.MINIMAL_PAPER && surface.luminance() > 0.35f
    return when (tone) {
        WeaveStatusTone.NEUTRAL -> scheme.surfaceVariant.copy(alpha = 0.62f)
        WeaveStatusTone.PROGRESS -> lerp(surface, scheme.primary, 0.10f)
        WeaveStatusTone.POSITIVE -> if (clear) lerp(surface, ClearGreen, 0.15f) else lerp(surface, scheme.secondary, 0.16f)
        WeaveStatusTone.CAUTION -> if (clear) lerp(surface, ClearAmber, 0.20f) else lerp(surface, scheme.tertiary, 0.16f)
        WeaveStatusTone.CRITICAL -> if (clear) lerp(surface, ClearRed, 0.15f) else lerp(surface, scheme.error, 0.16f)
    }
}

/** Amber for thick drawn marks. The text amber has to be so dark on white that a ring in it reads as brown. */
@Composable
internal fun weaveAmberMark(): Color = with(MaterialTheme.colorScheme) {
    if (LocalWeavePalette.current != WeavePalette.MINIMAL_PAPER && surface.luminance() > 0.35f) Color(0xFFC97A0A) else tertiary
}

private val ClearGreen = Color(0xFF14A873)
private val ClearAmber = Color(0xFFF0A21C)
private val ClearRed = Color(0xFFE5484D)

/** Section title placed above a panel; announced as a heading by TalkBack. */
@Composable
internal fun WeaveSectionHeading(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = WeaveUiTokens.sectionLabelHorizontal),
    ) {
        Text(
            text = title,
            style = WeaveSectionTitle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        if (supporting != null) {
            Text(
                text = supporting,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
internal fun WeaveIconTile(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f),
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val shape = RoundedCornerShape(WeaveUiTokens.iconTileRadius)
    Box(
        modifier = modifier
            .size(WeaveUiTokens.iconTile)
            .then(if (isGraphite()) Modifier.graphiteRaised(shape, base = container.compositeOver(MaterialTheme.colorScheme.surface)) else Modifier.clip(shape).background(container)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(WeaveUiTokens.iconSize))
    }
}

/**
 * A compact status label: a tone dot (or a small spinner while work is in progress) plus text.
 * The dot color animates once per state change; nothing loops while the state is stable.
 */
@Composable
internal fun WeaveStatusPill(
    text: String,
    tone: WeaveStatusTone,
    modifier: Modifier = Modifier,
    inProgress: Boolean = false,
    translate: Boolean = true,
) {
    val accent by animateColorAsState(weaveToneColor(tone), WeaveMotion.standard(), label = "status-pill-dot")
    val container by animateColorAsState(weaveToneContainer(tone), WeaveMotion.standard(), label = "status-pill")
    Surface(modifier = modifier, shape = CircleShape, color = container) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (inProgress) {
                WeaveBusy(
                    modifier = Modifier.size(10.dp),
                    color = accent,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
            }
            Spacer(Modifier.width(7.dp))
            Text(
                text = text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                translate = translate,
            )
        }
    }
}

/**
 * Inline guidance for a state the user can act on: what happened, then at most two actions.
 * Text wraps instead of truncating so long translations and large font scales stay readable.
 */
@Composable
internal fun WeaveNotice(
    icon: ImageVector,
    message: String,
    tone: WeaveStatusTone,
    modifier: Modifier = Modifier,
    title: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    translateMessage: Boolean = true,
) {
    val accent = weaveToneColor(tone)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.actionRadius),
        color = weaveToneContainer(tone),
        border = BorderStroke(WeaveUiTokens.panelBorderWidth, accent.copy(alpha = 0.28f)),
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(WeaveUiTokens.iconSize))
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    if (title != null) {
                        Text(title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    }
                    Text(
                        message,
                        color = if (title != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        translate = translateMessage,
                    )
                }
            }
            if (actionLabel != null && onAction != null || secondaryLabel != null && onSecondary != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (secondaryLabel != null && onSecondary != null) {
                        TextButton(onClick = onSecondary) { Text(secondaryLabel) }
                    }
                    if (actionLabel != null && onAction != null) {
                        TextButton(onClick = onAction) { Text(actionLabel, fontWeight = FontWeight.SemiBold) }
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
internal fun InformationDialog(
    title: String,
    header: (@Composable () -> Unit)? = null,
    sections: List<Pair<String, String>>,
    onDismiss: () -> Unit,
) {
    WeaveToolScreen(title = title, onDismiss = onDismiss) {
        // Information pages stay plain explanations: headed sections with a quiet accent rule,
        // no status colours, metrics or actions that would imply a live check.
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                top = 8.dp, bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (header != null) item { header() }
            items(
                items = sections,
                key = { it.first },
                contentType = { "information-section" },
            ) { (sectionTitle, body) ->
                Column(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal + 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(width = 3.dp, height = 14.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            sectionTitle,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    Text(
                        body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                }
            }
        }
    }
}

/** A rim that is bright where light falls on it and settles into the outline below. */
@Composable
internal fun weaveRimBrush(): androidx.compose.ui.graphics.Brush {
    if (isGraphite()) return androidx.compose.ui.graphics.SolidColor(Color.Transparent)
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.35f
    val top = Color.White.copy(alpha = if (dark) 0.16f else 0.95f)
    // Scale the outline's own strength: art palettes keep it translucent already.
    val bottom = scheme.outlineVariant.let { it.copy(alpha = it.alpha * if (dark) 0.7f else 0.62f) }
    return remember(top, bottom) { androidx.compose.ui.graphics.Brush.verticalGradient(listOf(top, bottom)) }
}
