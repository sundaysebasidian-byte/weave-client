package io.weave.client.ui

import androidx.compose.ui.layout.layout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.weave.client.R

private class Layer(val icon: ImageVector, val title: String, val onClick: (() -> Unit)? = null)

/** The layers a connection falls through. The one on top decides first. */
@Composable
internal fun RoutePriorityScreen(overrideTitle: String, onOpenOverride: () -> Unit, onDismiss: () -> Unit) {
    val copy = rememberAppOwnedCopy()
    val layers = listOf(
        Layer(WeaveIcons.Apps, copy("应用规则")),
        Layer(Icons.Rounded.Code, overrideTitle, onOpenOverride),
        Layer(WeaveIcons.Rules, copy("本地域名 / IP 规则")),
        Layer(WeaveIcons.Shapes, stringResource(R.string.svc_title)),
        Layer(WeaveIcons.CloudDown, copy("远程规则集")),
        Layer(Icons.Rounded.Language, copy("国内智能直连")),
        Layer(Icons.AutoMirrored.Rounded.CallSplit, copy("默认出口")),
    )
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(topStart = WeaveUiTokens.radiusLarge, topEnd = WeaveUiTokens.radiusLarge)
    WeaveToolScreen(title = "路由优先级", onDismiss = onDismiss) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 12.dp, bottom = 24.dp),
        ) {
            itemsIndexed(layers) { index, layer ->
                // Each card overlaps the one above and is a little wider and deeper in colour, like a stack seen from the front.
                val last = index == layers.lastIndex
                val edge = if (last) RoundedCornerShape(WeaveUiTokens.radiusLarge) else shape
                val side = 5.dp * (layers.lastIndex - index)
                Row(
                    Modifier
                        .zIndex(index.toFloat())
                        .padding(horizontal = side)
                        .layoutOverlap(if (index == 0) 0.dp else 18.dp)
                        .fillMaxWidth()
                        .clip(edge)
                        .background(scheme.primary.copy(alpha = 0.03f + 0.022f * index).compositeOver(scheme.surface))
                        .border(WeaveUiTokens.panelBorderWidth, scheme.outlineVariant, edge)
                        .then(if (layer.onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = layer.onClick))
                        .heightIn(min = if (last) 64.dp else 78.dp)
                        .padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = if (last) 14.dp else 30.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(layer.icon, null, Modifier.size(21.dp), tint = scheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Text(layer.title, Modifier.weight(1f), translate = false, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyLarge)
                    if (layer.onClick != null) Icon(
                        Icons.Rounded.ChevronRight, null, Modifier.size(18.dp).mirrorInRtl(), tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Draws this item over the bottom of the one before it. */
private fun Modifier.layoutOverlap(by: androidx.compose.ui.unit.Dp) = layout { measurable, constraints ->
    val item = measurable.measure(constraints)
    val up = by.roundToPx()
    layout(item.width, item.height - up) { item.placeRelative(0, -up) }
}
