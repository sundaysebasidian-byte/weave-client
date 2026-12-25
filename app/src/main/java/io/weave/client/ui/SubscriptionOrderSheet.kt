package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.weave.client.domain.Subscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs

private class OrderDrag(val id: String, val startTop: Int, val height: Int) {
    var top by mutableFloatStateOf(startTop.toFloat())

    fun target(list: LazyListState): Int? {
        val rows = list.layoutInfo.visibleItemsInfo
        val active = rows.firstOrNull { it.key == id } ?: return null
        return if (top > active.offset) {
            rows.lastOrNull { it.index > active.index && top + height > it.offset + it.size / 2f }
        } else {
            rows.firstOrNull { it.index < active.index && top < it.offset + it.size / 2f }
        }?.index
    }
}

internal fun orderScrollFraction(top: Float, height: Int, viewport: Int, edge: Float): Float {
    val band = minOf(edge, (viewport - height) / 2f)
    if (band <= 0f) return 0f
    return when {
        top < band -> ((top - band) / band).coerceAtLeast(-1f)
        top + height > viewport - band -> ((top + height - viewport + band) / band).coerceAtMost(1f)
        else -> 0f
    }
}

// The list owns the gesture so row placement and recycling cannot move the pointer's origin.
private fun Modifier.orderGestures(list: LazyListState, rtl: Boolean, update: (OrderDrag?) -> Unit) =
    pointerInput(list, rtl) {
        val handle = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val fromStart = if (rtl) size.width - down.position.x else down.position.x
            if (fromStart !in 0f..handle) return@awaitEachGesture
            val row = list.layoutInfo.visibleItemsInfo.firstOrNull {
                abs(down.position.y - it.offset - it.size / 2f) <= handle / 2f
            } ?: return@awaitEachGesture
            val drag = OrderDrag(row.key as String, row.offset, row.size)
            var started = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || !change.pressed || change.isConsumed) break
                    val delta = change.position.y - down.position.y
                    if (!started && abs(delta) <= viewConfiguration.touchSlop) continue
                    started = true
                    change.consume()
                    drag.top = drag.startTop + delta
                    update(drag)
                }
            } finally {
                if (started) update(null)
            }
        }
    }

@Composable
internal fun SubscriptionOrderSheet(rows: List<Subscription>, epoch: String?, close: () -> Unit,
    save: suspend (String, List<String>, List<String>) -> Unit) {
    val original = rememberSaveable { ArrayList(rows.map { it.id }) }
    val owner by rememberSaveable { mutableStateOf(epoch) }
    val names = remember(rows) { rows.associate { it.id to it.name } }
    var order by rememberSaveable { mutableStateOf(original) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val stale = owner == null || owner != epoch || names.keys != original.toSet()
    val enabled = !busy && !stale
    val animate = homeMotionAllowed()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    var dragging by remember { mutableStateOf<OrderDrag?>(null) }

    fun move(id: String, to: Int) {
        val from = order.indexOf(id)
        if (!enabled || from < 0 || to !in order.indices || from == to) return
        val first = list.firstVisibleItemIndex
        if (from == first || to == first) {
            // Otherwise LazyColumn anchors the old first key and scrolls with it.
            list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        }
        order = ArrayList(order).apply { add(to, removeAt(from)) }
        if (dragging == null && list.layoutInfo.visibleItemsInfo.none { it.index == to }) {
            scope.launch { list.scrollToItem(to) }
        }
    }

    LaunchedEffect(dragging, density) {
        val drag = dragging ?: return@LaunchedEffect
        val edge = with(density) { 48.dp.toPx() }
        val speed = with(density) { 600.dp.toPx() }
        var previous = withFrameNanos { it }
        while (dragging === drag) {
            val now = withFrameNanos { it }
            val elapsed = (now - previous).coerceAtMost(50_000_000L) / 1_000_000_000f
            previous = now
            val fraction = orderScrollFraction(drag.top, drag.height, list.layoutInfo.viewportSize.height, edge)
            val canScroll = (fraction < 0f && list.canScrollBackward) || (fraction > 0f && list.canScrollForward)
            if (canScroll && list.scrollBy(fraction * speed * elapsed) != 0f) {
                drag.target(list)?.let { move(drag.id, it) }
            }
        }
    }
    val gesture = if (!enabled) Modifier else Modifier.orderGestures(list, rtl) { drag ->
        dragging = drag
        drag?.target(list)?.let { move(drag.id, it) }
    }
    WeaveFormSheet(onDismissRequest = close, locked = busy, title = { Text("订阅排序") },
        text = {
            Column {
                if (failed || stale) Text("保存失败，请重新打开", color = MaterialTheme.colorScheme.error)
                LazyColumn(state = list, modifier = gesture.testTag("subscription-order")) {
                    itemsIndexed(order, key = { _, id -> id }) { index, id ->
                        val drag = dragging?.takeIf { it.id == id }
                        val placement = when {
                            !animate -> Modifier
                            drag == null -> Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                            else -> Modifier.zIndex(1f).graphicsLayer {
                                val layout = list.layoutInfo
                                val visible = layout.visibleItemsInfo.firstOrNull { it.key == id }
                                val lastTop = (layout.viewportSize.height - drag.height).coerceAtLeast(0)
                                translationY = drag.top.coerceIn(0f, lastTop.toFloat()) - (visible?.offset ?: drag.startTop)
                                scaleX = 1.01f
                                scaleY = 1.03f
                            }.background(
                                if (isGraphite()) Graphite.raised else MaterialTheme.colorScheme.surfaceContainerHigh,
                                RoundedCornerShape(WeaveUiTokens.radiusSmall),
                            )
                        }
                        Row(placement.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(48.dp).testTag("subscription-drag-$id"), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.DragHandle, localizedContentDescription("拖动排序"))
                            }
                            Text(names[id].orEmpty(), Modifier.weight(1f), translate = false, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { move(id, index - 1) }, enabled = enabled && index > 0,
                                modifier = Modifier.size(48.dp).testTag("subscription-up-$id")) {
                                Icon(Icons.Rounded.KeyboardArrowUp, localizedContentDescription("上移") + " " + names[id].orEmpty())
                            }
                            IconButton(onClick = { move(id, index + 1) }, enabled = enabled && index < order.lastIndex,
                                modifier = Modifier.size(48.dp).testTag("subscription-down-$id")) {
                                Icon(Icons.Rounded.KeyboardArrowDown, localizedContentDescription("下移") + " " + names[id].orEmpty())
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(modifier = Modifier.testTag("subscription-order-save"), enabled = enabled && order != original, onClick = {
                busy = true
                scope.launch {
                    try {
                        save(requireNotNull(owner), original, order)
                        close()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } },
    )
}
