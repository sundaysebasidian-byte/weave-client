package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun SubscriptionOrbitButton(subscription: Subscription, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val copy = rememberAppOwnedCopy()
    val action = copy("搜索节点或协议") + " · " + subscription.name
    Box(
        Modifier.testTag("subscription-nodes-${subscription.id}")
            .size(WeaveUiTokens.minTouchTarget)
            .pressScale(interaction, 0.94f)
            .clip(CircleShape)
            .clickable(interaction, androidx.compose.foundation.LocalIndication.current, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = action },
        contentAlignment = Alignment.Center,
    ) {
        NodeOrbit(subscription.nodeCount, Modifier.size(46.dp))
    }
}

/** Distribute the beads over tilted ellipses. Dense catalogs saturate; the adjacent count stays exact. */
@Composable
private fun NodeOrbit(count: Int, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.drawWithCache {
        val radius = size.minDimension * 0.41f
        val outline = Stroke(0.65.dp.toPx())
        // Three to an orbit is as full as it gets: more beads fused into a string of them.
        val beads = count.coerceIn(0, 9)
        val positions = List(beads) { i ->
            val orbit = i % 3
            val orbitSize = (beads + 2 - orbit) / 3
            val angle = PI * (2.0 * (i / 3) / orbitSize + orbit * 0.31)
            Offset(size.width / 2, size.height / 2) + Offset(cos(angle).toFloat() * radius, sin(angle).toFloat() * radius * 0.48f)
        }
        val colors = listOf(scheme.primary, scheme.secondary, scheme.tertiary)
        onDrawBehind {
            for (i in 0..2) {
                rotate(-32f + 60f * i) {
                    drawOval(colors[i].copy(alpha = 0.5f), center - Offset(radius, radius * 0.48f),
                        androidx.compose.ui.geometry.Size(radius * 2, radius * 0.96f), style = outline)
                    for (index in i until beads step 3) {
                        val bead = positions[index]
                        drawCircle(scheme.surface, 2.3.dp.toPx(), bead)
                        drawCircle(colors[i], 1.65.dp.toPx(), bead)
                    }
                }
            }
        }
    })
}

/** Uses only the picker catalog. Opening this view does not load the subscription editor or run probes. */
@Composable
internal fun SubscriptionNodesPreview(subscription: Subscription, nodes: List<ProxyNode>, close: () -> Unit) {
    var query by remember(subscription.id) { mutableStateOf("") }
    val nameHints = rememberPickerNameHints(nodes, subscription.id)
    val ranked = rememberRankedPickerNodes(
        nodes, remember { NodeHealthIndex(emptyList()) }, subscriptionId = subscription.id, nameHints = nameHints,
    )
    val matches = rememberFilteredPickerNodes(ranked, query)
    val compact = useCompactDialogChrome()
    val scheme = MaterialTheme.colorScheme
    WeaveDialog(
        onDismissRequest = close,
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
        title = if (compact) null else ({
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NodeOrbit(matches?.size ?: 0, Modifier.size(56.dp))
                Column {
                    Text(subscription.name, maxLines = 2, overflow = TextOverflow.Ellipsis, translate = false)
                    if (matches != null) {
                        Text("${matches.size} 个节点", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant,
                            modifier = Modifier.testTag("node-preview-count"))
                    }
                }
            }
        }),
        text = {
            val focus = LocalFocusManager.current
            val listState = rememberLazyListState()
            LaunchedEffect(query) { listState.scrollToItem(0) }
            Column(Modifier.fillMaxWidth()) {
                // Keep the only query field reachable, regardless of the results scroll position.
                LibrarySearchField(
                    "搜索节点或协议", "node-preview-search", query,
                    onQueryChange = { query = boundedSearchInput(it, 120) },
                    onSearch = { focus.clearFocus() }, horizontalPadding = 0.dp,
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("node-preview-list"),
                    state = listState,
                ) {
                    when {
                        matches == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        matches.isEmpty() -> item { Text("没有匹配的节点", Modifier.padding(vertical = 18.dp)) }
                        else -> itemsIndexed(matches) { index, node ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 13.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(Modifier.size(6.dp).background(scheme.secondary, CircleShape))
                                val label = if (nameHints != null && node.id in nameHints) pickerDisplayName(node, nameHints)
                                    else node.name
                                Text(label, modifier = Modifier.weight(1f), color = scheme.onSurface,
                                    fontSize = 15.sp, fontWeight = FontWeight.Medium, translate = false)
                                Text(node.protocol, color = scheme.onSurfaceVariant, fontSize = 12.sp, translate = false)
                            }
                            if (index < matches.lastIndex) WeaveDivider()
                        }
                    }
                }
            }
        },
    )
}
