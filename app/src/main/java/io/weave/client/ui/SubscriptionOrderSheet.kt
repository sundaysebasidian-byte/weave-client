package io.weave.client.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.weave.client.domain.Subscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    fun move(id: String, step: Int) {
        val from = order.indexOf(id)
        val to = from + step
        if (!enabled || from < 0 || to !in order.indices) return
        order = ArrayList(order).apply { add(to, removeAt(from)) }
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.none { it.index == to }) scope.launch { list.scrollToItem(to) }
    }
    WeaveFormSheet(onDismissRequest = close, locked = busy, title = { Text("订阅排序") },
        text = {
            Column {
                if (failed || stale) Text("保存失败，请重新打开", color = MaterialTheme.colorScheme.error)
                LazyColumn(state = list, modifier = Modifier.testTag("subscription-order")) {
                    itemsIndexed(order, key = { _, id -> id }) { index, id ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(48.dp).testTag("subscription-drag-$id").pointerInput(id, enabled) {
                                if (!enabled) return@pointerInput
                                var offset = 0f
                                detectVerticalDragGestures(onDragStart = { offset = 0f }) { change, dy ->
                                    change.consume()
                                    offset += dy
                                    val height = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
                                        ?.size?.toFloat()?.takeIf { it > 0 } ?: 56.dp.toPx()
                                    while (kotlin.math.abs(offset) >= height * 0.6f) {
                                        val step = if (offset > 0) 1 else -1
                                        move(id, step)
                                        offset -= step * height
                                    }
                                }
                            }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.DragHandle, localizedContentDescription("拖动排序"))
                            }
                            Text(names[id].orEmpty(), Modifier.weight(1f), translate = false, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { move(id, -1) }, enabled = enabled && index > 0,
                                modifier = Modifier.size(48.dp).testTag("subscription-up-$id")) {
                                Icon(Icons.Rounded.KeyboardArrowUp, localizedContentDescription("上移") + " " + names[id].orEmpty())
                            }
                            IconButton(onClick = { move(id, 1) }, enabled = enabled && index < order.lastIndex,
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
