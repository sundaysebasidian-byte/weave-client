package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.domain.Subscription
import io.weave.client.domain.TrafficFormat
import io.weave.client.subscription.QuotaCycle
import io.weave.client.subscription.SubscriptionSecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime

private val quotaDraftSaver = mapSaver<SnapshotStateMap<String, String>>(
    save = { it.toMap() },
    restore = { state -> mutableStateMapOf<String, String>().apply {
        for ((id, value) in state) if (value is String) put(id, value)
    } },
)

@Composable
internal fun QuotaBoard(
    subscriptions: List<Subscription>, refresh: suspend (String) -> Unit,
    readCycleDay: (suspend (String) -> Int)? = null,
    writeCycleDay: (suspend (String, Int) -> Unit)? = null,
    close: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    // Opening the store reads and decrypts, so leave that to the first background access.
    val store by remember(app) { lazy { SubscriptionSecretStore(app) } }
    val sources = subscriptions.filter { it.remote || it.quota != null }
    val scope = rememberCoroutineScope()
    val notices = remember { mutableStateMapOf<String, Int>() }
    // The save job outlives any particular LazyColumn row composition.
    val savedDays = remember { mutableStateMapOf<String, Int>() }
    val drafts = rememberSaveable(saver = quotaDraftSaver) { mutableStateMapOf<String, String>() }
    val sourceIds = remember(sources) { sources.mapTo(mutableSetOf()) { it.id } }
    val currentSourceIds by rememberUpdatedState(sourceIds)
    LaunchedEffect(sourceIds) {
        savedDays.keys.retainAll(sourceIds)
        drafts.keys.retainAll(sourceIds)
        notices.keys.retainAll(sourceIds)
    }
    var busy by remember { mutableStateOf<String?>(null) }
    WeaveToolScreen(stringResource(R.string.net_quotas), onDismiss = close, secure = true) {
        LazyColumn(modifier = Modifier.testTag("quota-board-list"), contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (sources.isEmpty()) item { WeaveStateBlock(stringResource(R.string.net_no_plan), icon = WeaveIcons.Pie, translate = false) }
            val enabled = sources.filter { it.remote && it.enabled }
            if (enabled.size > 1) item("batch") {
                TextButton(enabled = busy == null, onClick = {
                    if (busy != null) return@TextButton
                    busy = enabled.first().id
                    scope.launch {
                        try {
                            for (source in enabled) {
                                busy = source.id
                                notices.remove(source.id)
                                notices[source.id] = try {
                                    refresh(source.id)
                                    R.string.net_updated
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) { R.string.net_no_usage }
                            }
                        } finally { busy = null }
                    }
                }) { Text(stringResource(R.string.quota_every, enabled.size), translate = false) }
            }
            items(sources, key = { it.id }) { sub ->
                val id = sub.id
                val saved = savedDays[id]
                val day = drafts[id] ?: saved?.takeIf { it > 0 }?.toString().orEmpty()
                LaunchedEffect(id) {
                    if (savedDays[id] != null) return@LaunchedEffect
                    try {
                        val stored = readCycleDay?.invoke(id) ?: withContext(Dispatchers.IO) { store.cycleDay(id) }
                        currentCoroutineContext().ensureActive()
                        if (id in currentSourceIds) savedDays[id] = stored
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (id in currentSourceIds) notices[id] = R.string.net_error
                    }
                }
                fun perform(error: Int, block: suspend () -> Unit) {
                    if (busy != null) return
                    busy = id
                    notices.remove(id)
                    scope.launch {
                        try {
                            block()
                            if (id in currentSourceIds) notices[id] = R.string.net_updated
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (id in currentSourceIds) notices[id] = error
                        } finally { busy = null }
                    }
                }
                LiquidGlassPanel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(sub.name, style = MaterialTheme.typography.titleMedium, translate = false)
                        val quota = sub.quota
                        if (quota != null) {
                            val total = if (quota.totalBytes > 0) TrafficFormat.bytes(quota.totalBytes) else "—"
                            val used = if (quota.incompleteCounters || quota.usedBytes < 0) "—" else TrafficFormat.bytes(quota.usedBytes)
                            Text("$used / $total", translate = false,
                                style = MaterialTheme.typography.headlineSmall.merge(TabularNumbers))
                            if (quota.totalBytes > 0 && !quota.incompleteCounters && quota.usedBytes >= 0) {
                                QuotaThreads(quota.usedFraction)
                                val left = (quota.totalBytes - quota.usedBytes).coerceAtLeast(0L)
                                Text(stringResource(R.string.quota_left, TrafficFormat.bytes(left)), translate = false)
                            }
                        }
                        val cycle = QuotaCycle.forecast(saved ?: 0, quota, ZonedDateTime.now())
                        if (cycle != null) {
                            val label = cycle.daysRemaining?.let { stringResource(R.string.net_estimate, it, cycle.reset.toString()) }
                                ?: stringResource(R.string.net_reset, cycle.reset.toString())
                            Text(label, translate = false)
                        }
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            OutlinedTextField(day, { if (it.length <= 2 && it.all { c -> c in '0'..'9' }) drafts[id] = it },
                                Modifier.weight(1f).testTag("quota-cycle-day-$id"), label = { Text(stringResource(R.string.net_reset_day), translate = false) },
                                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                enabled = saved != null && busy == null, placeholder = { Text("1 – 31", translate = false) })
                            val value = if (day.isBlank()) 0 else day.toIntOrNull() ?: -1
                            TextButton(modifier = Modifier.testTag("quota-cycle-save-$id"),
                                enabled = busy == null && value in 0..31 && saved != null && saved != value,
                                onClick = { perform(R.string.net_error) {
                                    if (writeCycleDay != null) writeCycleDay(id, value)
                                    else withContext(Dispatchers.IO) { store.setCycleDay(id, value) }
                                    if (id in currentSourceIds) {
                                        savedDays[id] = value
                                        drafts.remove(id)
                                    }
                                } }) { Text(stringResource(R.string.net_save), translate = false) }
                        }
                        if (sub.remote) TextButton(enabled = busy == null, onClick = {
                            perform(R.string.net_no_usage) { refresh(id) }
                        }) { Text(stringResource(R.string.net_refresh_usage), translate = false) }
                        if (busy == id) LinearProgressIndicator(Modifier.fillMaxWidth())
                        notices[id]?.let { Text(stringResource(it), translate = false, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuotaThreads(fraction: Float) {
    val ink = MaterialTheme.colorScheme.primary
    val accent = MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.fillMaxWidth().height(36.dp)) {
        val brush = Brush.horizontalGradient(listOf(ink, accent))
        repeat(9) { i ->
            val y = size.height * (0.12f + i * .095f)
            val path = Path().apply {
                moveTo(0f, y)
                cubicTo(size.width * .38f, size.height - y, size.width * .64f, y, size.width, size.height - y)
            }
            val line = Stroke(1.dp.toPx())
            drawPath(path, ink.copy(alpha = .12f), style = line)
            clipRect(right = size.width * fraction) {
                drawPath(path, brush, style = line)
            }
        }
    }
}
