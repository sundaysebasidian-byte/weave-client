package io.weave.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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
            verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.listGap),
        ) {
            itemsIndexed(layers) { index, layer ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .weaveCard(false)
                        .then(if (layer.onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = layer.onClick))
                        .heightIn(min = 60.dp)
                        .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${index + 1}", Modifier.widthIn(min = 22.dp), translate = false, color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.titleMedium.merge(TabularNumbers))
                    WeaveRowIcon(layer.icon)
                    Spacer(Modifier.width(WeaveUiTokens.rowIconGap))
                    Text(layer.title, Modifier.weight(1f), translate = false, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 21.sp)
                    if (layer.onClick != null) Icon(
                        Icons.Rounded.ChevronRight, null, Modifier.size(WeaveUiTokens.iconSize).mirrorInRtl(), tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
