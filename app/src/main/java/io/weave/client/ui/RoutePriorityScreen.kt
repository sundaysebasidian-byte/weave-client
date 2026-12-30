package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    WeaveToolScreen(title = "路由优先级", onDismiss = onDismiss) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 12.dp, bottom = 24.dp),
        ) {
            itemsIndexed(layers) { index, layer ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(if (layer.onClick == null) Modifier else Modifier.clip(RoundedCornerShape(WeaveUiTokens.radiusLarge))
                            .clickable(role = Role.Button, onClick = layer.onClick))
                        // One stroke from the first layer to the last, thinning as it falls through.
                        .drawBehind {
                            val x = 28.dp.toPx().let { if (layoutDirection == LayoutDirection.Rtl) size.width - it else it }
                            val middle = size.height / 2f
                            val width = (3.6f - index * 0.35f).dp.toPx()
                            if (index > 0) drawLine(scheme.onSurface, Offset(x, 0f), Offset(x, middle), width, StrokeCap.Round)
                            if (index < layers.lastIndex) drawLine(scheme.onSurface, Offset(x, middle), Offset(x, size.height),
                                width - 0.4.dp.toPx(), StrokeCap.Round)
                        }
                        .heightIn(min = 76.dp)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(56.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(34.dp).background(scheme.background, CircleShape).border(1.5.dp, scheme.onSurface, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(layer.icon, null, Modifier.size(18.dp), tint = scheme.onSurface) }
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(layer.title, Modifier.weight(1f), translate = false, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp)
                    Spacer(Modifier.width(12.dp))
                    if (layer.onClick != null) Icon(
                        Icons.Rounded.ChevronRight, null, Modifier.size(WeaveUiTokens.iconSize).mirrorInRtl(), tint = scheme.onSurfaceVariant,
                    ) else Text("${index + 1}", translate = false, color = scheme.onSurfaceVariant, fontFamily = FontFamily.Serif,
                        style = MaterialTheme.typography.titleMedium.merge(TabularNumbers))
                    Spacer(Modifier.width(4.dp))
                }
            }
        }
    }
}
