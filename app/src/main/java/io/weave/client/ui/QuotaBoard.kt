package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlin.math.PI
import kotlin.math.sin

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
    var refreshingAll by remember { mutableStateOf(false) }
    // The reset day is edited behind a tap, so its sheet outlives whichever card scrolled away.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(sourceIds) {
        for (id in sourceIds) {
            if (savedDays[id] != null) continue
            try {
                val stored = readCycleDay?.invoke(id) ?: withContext(Dispatchers.IO) { store.cycleDay(id) }
                currentCoroutineContext().ensureActive()
                savedDays[id] = stored
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notices[id] = R.string.net_error
            }
        }
    }
    fun perform(id: String, error: Int, block: suspend () -> Unit) {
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
    val enabled = sources.filter { it.remote && it.enabled }
    fun refreshAll() {
        if (busy != null) return
        busy = enabled.first().id
        refreshingAll = true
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
            } finally {
                busy = null
                refreshingAll = false
            }
        }
    }
    val everyLabel = stringResource(R.string.quota_every, enabled.size)
    WeaveToolScreen(stringResource(R.string.net_quotas), onDismiss = close, secure = true, actions = {
        if (enabled.isNotEmpty()) HeaderActionButton(Icons.Rounded.Sync, everyLabel, ::refreshAll,
            Modifier.testTag("quota-refresh-all"), enabled = busy == null, busy = refreshingAll)
    }) {
        if (sources.isEmpty()) WeaveEmptyPage(stringResource(R.string.net_no_plan), Modifier.weight(1f).padding(horizontal = 20.dp))
        else LazyColumn(modifier = Modifier.testTag("quota-board-list"), contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(sources, key = { it.id }) { sub ->
                QuotaCard(sub, savedDays[sub.id] ?: 0, notices[sub.id], busy == sub.id) { editing = sub.id }
            }
        }
        sources.find { it.id == editing }?.let { sub ->
            val id = sub.id
            val saved = savedDays[id]
            val day = drafts[id] ?: saved?.takeIf { it > 0 }?.toString().orEmpty()
            WeaveSheet({ editing = null }, title = sub.name, translateTitle = false, secure = true) {
                Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(day, { if (it.length <= 2 && it.all { c -> c in '0'..'9' }) drafts[id] = it },
                            Modifier.weight(1f).testTag("quota-cycle-day-$id"),
                            label = { Text(stringResource(R.string.net_reset_day), translate = false) },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            enabled = saved != null && busy == null, placeholder = { Text("1 – 31", translate = false) })
                        val value = if (day.isBlank()) 0 else day.toIntOrNull() ?: -1
                        TextButton(modifier = Modifier.testTag("quota-cycle-save-$id"),
                            enabled = busy == null && value in 0..31 && saved != null && saved != value,
                            onClick = { perform(id, R.string.net_error) {
                                if (writeCycleDay != null) writeCycleDay(id, value)
                                else withContext(Dispatchers.IO) { store.setCycleDay(id, value) }
                                if (id in currentSourceIds) {
                                    savedDays[id] = value
                                    drafts.remove(id)
                                }
                            } }) { Text(stringResource(R.string.net_save), translate = false) }
                    }
                    if (sub.remote) TextButton(enabled = busy == null, onClick = {
                        perform(id, R.string.net_no_usage) { refresh(id) }
                    }) { Text(stringResource(R.string.net_refresh_usage), translate = false) }
                    notices[id]?.let { Text(stringResource(it), translate = false, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (busy == id) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** One plan: what is left, large; one stroke for what is gone; the rest behind a tap. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuotaCard(sub: Subscription, cycleDay: Int, notice: Int?, busy: Boolean, open: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val muted = scheme.onSurfaceVariant
    val quota = sub.quota
    LiquidGlassPanel(Modifier.fillMaxWidth().testTag("quota-cycle-open-${sub.id}"), onClick = open) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(sub.name, Modifier.weight(1f).padding(end = 10.dp), translate = false, fontSize = 15.sp,
                    fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                quota?.expireAtMillis?.takeIf { it > 0 }?.let { expires ->
                    val left = expires - System.currentTimeMillis()
                    Text(if (left <= 0) stringResource(R.string.library_expired)
                        else stringResource(R.string.mt_days, ((left + DAY_MILLIS - 1) / DAY_MILLIS).toString()),
                        translate = false, color = muted, fontSize = 12.sp)
                }
            }
            if (quota != null) {
                val known = !quota.incompleteCounters && quota.usedBytes >= 0
                val capped = quota.totalBytes > 0
                val used = if (known) TrafficFormat.bytes(quota.usedBytes) else "—"
                val total = if (capped) TrafficFormat.bytes(quota.totalBytes) else "—"
                val amount = when {
                    !known -> "—"
                    capped -> TrafficFormat.bytes((quota.totalBytes - quota.usedBytes).coerceAtLeast(0L))
                    else -> used
                }
                val caption = when {
                    !known -> ""
                    capped -> stringResource(R.string.library_left)
                    else -> stringResource(R.string.mt_used)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.Bottom) {
                    Text(amount.substringBefore(' '), translate = false, fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Medium, fontSize = 48.sp, lineHeight = 56.sp,
                        style = MaterialTheme.typography.headlineLarge.merge(TabularNumbers))
                    Text("${amount.substringAfter(' ', "")} $caption".trim(), Modifier.padding(bottom = 10.dp),
                        translate = false, color = muted, fontSize = 14.sp)
                }
                if (known && capped) QuotaStroke(quota.usedFraction)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    // Without a limit the large number above already says what was used.
                    if (capped) Text(stringResource(R.string.ctl_used, used, total), Modifier.padding(end = 12.dp),
                        translate = false, color = muted, fontSize = 13.sp)
                    else Spacer(Modifier)
                    QuotaReset(cycleDay, sub)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { QuotaReset(cycleDay, sub) }
            }
            notice?.let { Text(stringResource(it), translate = false, color = muted, fontSize = 13.sp) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun QuotaReset(cycleDay: Int, sub: Subscription) {
    val cycle = QuotaCycle.forecast(cycleDay, sub.quota, ZonedDateTime.now())
    val label = when {
        cycle == null -> stringResource(R.string.net_reset_day)
        else -> cycle.daysRemaining?.let { stringResource(R.string.net_estimate, it, cycle.reset.toString()) }
            ?: stringResource(R.string.net_reset, cycle.reset.toString())
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f, fill = false), translate = false, color = muted, fontSize = 13.sp)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp).mirrorInRtl(), tint = muted)
    }
}

/** The used part of a plan, drawn heavier in its middle, ending in a dot. */
@Composable
private fun QuotaStroke(fraction: Float) {
    val ink = MaterialTheme.colorScheme.onSurface
    val track = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(22.dp).padding(horizontal = 5.dp)) {
        val y = size.height / 2f
        fun x(part: Float) = (size.width * part).let { if (layoutDirection == LayoutDirection.Rtl) size.width - it else it }
        drawLine(track, Offset(x(0f), y), Offset(x(1f), y), 2.dp.toPx(), StrokeCap.Round)
        val steps = 48
        for (i in 0 until steps) {
            val swell = sin(PI * (i + 0.5) / steps).toFloat()
            drawLine(ink, Offset(x(fraction * i / steps), y), Offset(x(fraction * (i + 1) / steps), y),
                (1.5f + 4.5f * swell).dp.toPx(), StrokeCap.Round)
        }
        drawCircle(ink, 5.dp.toPx(), Offset(x(fraction), y))
    }
}

private const val DAY_MILLIS = 86_400_000L
