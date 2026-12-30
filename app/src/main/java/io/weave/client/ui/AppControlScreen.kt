package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.core.control.AppAlerts
import io.weave.client.core.control.AppControl
import io.weave.client.core.control.AppControlBook
import io.weave.client.core.control.AppControlRuntime
import io.weave.client.core.control.ForegroundApps
import io.weave.client.core.control.LimitPeriod
import io.weave.client.core.control.LiveControl
import io.weave.client.core.control.LiveControls
import io.weave.client.core.control.remainingControlQuota
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.data.AppControlStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.TrafficFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ControlTool(val title: Int, val icon: ImageVector, val keywords: List<String>) {
    APPS(R.string.ctl_title, WeaveIcons.AppLimit, listOf("firewall", "block", "background", "metered", "limit", "quota", "data")),
    REPORT(R.string.rpt_title, WeaveIcons.Report, listOf("report", "weekly", "monthly", "stability", "alert")),
    CAPTURE(R.string.cap_title, WeaveIcons.Record, listOf("PCAP", "Wireshark", "packets")),
}

/** Other packages with the same system ID are limited together; null means the app cannot be limited. */
internal typealias UidMates = List<String>

internal interface AppControlSource {
    /** Throws when the saved limits cannot be read. */
    suspend fun book(): AppControlBook
    suspend fun put(control: AppControl)
    suspend fun remove(packageName: String)
    suspend fun reset()
    suspend fun setNodeAlerts(on: Boolean)
    /** Null while no VPN session runs or the service does not answer. */
    suspend fun live(changed: Boolean): LiveControls?
    suspend fun mates(packageName: String): UidMates?
    /** Android's usage access, which only the user can grant and can take back at any time. */
    fun usageAccess(): Boolean
}

internal class StoredAppControls(private val context: Context) : AppControlSource {
    private val store = AppControlStore(context)
    override suspend fun book() = withContext(Dispatchers.IO) { store.book() }
    override suspend fun put(control: AppControl) = withContext(Dispatchers.IO) { store.put(control) }
    override suspend fun remove(packageName: String) = withContext(Dispatchers.IO) { store.remove(packageName) }
    override suspend fun reset() = withContext(Dispatchers.IO) { store.reset() }
    override suspend fun setNodeAlerts(on: Boolean) = withContext(Dispatchers.IO) { store.setNodeAlerts(on) }
    override fun usageAccess() = ForegroundApps.granted(context)
    override suspend fun live(changed: Boolean) = CoreClient.controls(changed)
    override suspend fun mates(packageName: String): UidMates? = withContext(Dispatchers.IO) {
        runCatching {
            @Suppress("DEPRECATION")
            val uid = context.packageManager.getPackageUid(packageName, 0)
            if (!AppControlRuntime.canControl(uid)) null
            else context.packageManager.getPackagesForUid(uid).orEmpty().filter { it != packageName }
        }.getOrNull()
    }
}

@Composable
internal fun AppControlScreen(apps: List<InstalledApp>, appsStatus: InstalledAppsStatus, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    AppControlScreen(remember(app) { StoredAppControls(app) }, apps, appsStatus,
        runtime.state == ConnectionState.CONNECTED, onDismiss)
}

private data class ControlEdit(val control: AppControl, val mates: UidMates, val existing: Boolean)

@Composable
internal fun AppControlScreen(
    source: AppControlSource, apps: List<InstalledApp>, appsStatus: InstalledAppsStatus, connected: Boolean, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val visible = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var book by remember { mutableStateOf<AppControlBook?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf<LiveControls?>(null) }
    var asked by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var editing by rememberToolDraft { mutableStateOf<ControlEdit?>(null) }
    var refused by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // Checked again after every trip to Android's settings.
    var access by remember { mutableStateOf(true) }
    val labels = remember(apps) { apps.associate { it.packageName to it.label } }
    fun label(name: String) = labels[name] ?: name

    LaunchedEffect(visible, connected, reload) {
        if (!visible) return@LaunchedEffect
        access = source.usageAccess()
        try {
            book = source.book()
            unreadable = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unreadable = true
        }
        while (connected) {
            access = source.usageAccess()
            live = source.live(changed = false)
            asked = true
            delay(3_000)
        }
        live = null
        asked = false
    }
    fun change(action: suspend () -> Unit) {
        scope.launch {
            failed = false
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
            if (connected) live = source.live(changed = true)
            reload++
        }
    }
    fun edit(name: String) {
        scope.launch {
            val mates = source.mates(name)
            val old = book?.apps?.find { it.packageName == name }
            // An uninstalled app keeps its row, so it can still be removed.
            if (mates == null && old == null) refused = name
            else editing = ControlEdit(old ?: AppControl(name), mates.orEmpty(), old != null)
        }
    }

    WeaveToolScreen(title = stringResource(R.string.ctl_title), onDismiss = onDismiss, secure = true) {
        val current = book
        val active = live?.takeIf { connected && it.enforced }?.apps
        if (!unreadable && current != null && current.apps.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)) {
                if (failed) WeaveNotice(WeaveIcons.Alert, stringResource(R.string.ctl_save_failed), WeaveStatusTone.CRITICAL,
                    translateMessage = false)
                WeaveEmptyPage(
                    stringResource(R.string.ctl_all_online), Modifier.weight(1f), detail = stringResource(R.string.ctl_empty),
                    actionLabel = stringResource(R.string.ctl_add), onAction = { picking = true },
                    actionModifier = Modifier.testTag("control-add"),
                )
            }
        } else Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                unreadable -> WeaveNotice(WeaveIcons.Alert, stringResource(R.string.ctl_unreadable), WeaveStatusTone.CRITICAL,
                    translateMessage = false, actionLabel = stringResource(R.string.ctl_reset), onAction = { change(source::reset) },
                    modifier = Modifier.testTag("control-unreadable"))
                current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> {
                    val limited = current.apps
                    if (failed) WeaveNotice(WeaveIcons.Alert, stringResource(R.string.ctl_save_failed), WeaveStatusTone.CRITICAL,
                        translateMessage = false)
                    if (limited.isNotEmpty() && !connected) WeaveNotice(WeaveIcons.Info, stringResource(R.string.ctl_off),
                        WeaveStatusTone.NEUTRAL, translateMessage = false, modifier = Modifier.testTag("control-off"))
                    if (limited.isNotEmpty() && connected && asked && live?.enforced != true) WeaveNotice(WeaveIcons.Alert,
                        stringResource(R.string.ctl_not_enforced), WeaveStatusTone.CRITICAL, translateMessage = false,
                        modifier = Modifier.testTag("control-not-enforced"))
                    val waiting = limited.filter { it.background }
                    if (waiting.isNotEmpty() && !access) WeaveNotice(WeaveIcons.Alert,
                        stringResource(R.string.ctl_access_lost, waiting.joinToString { label(it.packageName) }), WeaveStatusTone.CRITICAL,
                        translateMessage = false, actionLabel = stringResource(R.string.ctl_access_open),
                        onAction = { openUsageAccess(context) }, modifier = Modifier.testTag("control-access-lost"))
                    if (limited.any { it.limitBytes > 0 }) AlertsOffNotice(visible)
                    for (control in limited) ControlRow(label(control.packageName), control, active?.get(control.packageName)) {
                        edit(control.packageName)
                    }
                    Button(onClick = { picking = true }, enabled = limited.size < AppControlStore.MAX_APPS,
                        modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("control-add")) {
                        Text(stringResource(R.string.ctl_add), translate = false)
                    }
                }
            }
        }
        if (picking) AppPickerDialog(apps = apps, status = appsStatus, onDismiss = { picking = false }, onSelect = { picking = false; edit(it) })
        refused?.let { name ->
            WeaveDialog(onDismissRequest = { refused = null }, title = { Text(label(name), translate = false) },
                confirmButton = { TextButton(onClick = { refused = null }) { Text("关闭") } },
                text = { Text(stringResource(R.string.ctl_system), translate = false) })
        }
        editing?.let { edit ->
            ControlDialog(label(edit.control.packageName), edit, active?.get(edit.control.packageName), ::label, access, onDismiss = { editing = null },
                onRemove = { editing = null; change { source.remove(edit.control.packageName) } },
                onSave = { control -> editing = null; change { source.put(control) } })
        }
    }
}

/** Reminders are useless while Android hides them; [visible] re-checks after a trip to Settings. */
@Composable
internal fun AlertsOffNotice(visible: Boolean) {
    val context = LocalContext.current
    val hidden = remember(visible) {
        val manager = NotificationManagerCompat.from(context)
        !manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(AppAlerts.CHANNEL)?.importance == android.app.NotificationManager.IMPORTANCE_NONE
    }
    if (hidden) WeaveNotice(WeaveIcons.Alert, stringResource(R.string.ctl_alerts_off), WeaveStatusTone.CAUTION, translateMessage = false,
        actionLabel = stringResource(R.string.ctl_alerts_open), onAction = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
}

/** Older versions list every app instead of opening Weave's own entry. */
private fun openUsageAccess(context: Context) {
    val open = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(Intent(open).setData(Uri.fromParts("package", context.packageName, null))) }
        .recoverCatching { context.startActivity(open) }
}

@Composable
private fun ControlRow(label: String, control: AppControl, live: LiveControl?, onClick: () -> Unit) {
    val limit = control.limitBytes.takeIf { it > 0 }?.let { TrafficFormat.bytes(it).replace(".0 ", " ") }
    val observedUsed = live?.takeIf { it.usageKnown }?.used
    val meter = limitMeter(observedUsed, control.limitBytes)
    val used = if (meter != null && observedUsed != null) TrafficFormat.bytes(observedUsed).replace(".0 ", " ") else null
    val remaining = remainingControlQuota(observedUsed, control.limitBytes, live?.usageKnown == true)
    val quotaText = if (limit == null) null else if (remaining == null) stringResource(R.string.ctl_usage_unavailable)
        else stringResource(R.string.ctl_remaining, TrafficFormat.bytes(remaining).replace(".0 ", " "))
    val periodLabel = if (limit == null) null else stringResource(if (control.period == LimitPeriod.DAY) R.string.ctl_day else R.string.ctl_month)
    val description = listOfNotNull(
        label,
        if (control.damaged) stringResource(R.string.ctl_damaged) else null,
        if (control.background) stringResource(R.string.ctl_background) else null,
        if (control.metered) stringResource(R.string.ctl_metered) else null,
        if (control.offScreen) stringResource(R.string.ctl_offscreen) else null,
        periodLabel,
        if (limit != null && used != null) stringResource(R.string.ctl_used, used, limit) else limit,
        quotaText,
        if (limit != null && control.stopAtLimit) stringResource(R.string.ctl_stop) else null,
        if (live?.blocked == true) stringResource(R.string.ctl_blocked) else null,
    ).joinToString(", ")
    LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .testTag("control-${control.packageName}")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box {
                    OwnerIcon(control.packageName)
                    if (live?.blocked == true) Icon(WeaveIcons.AppLimit, null,
                        Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 3.dp)
                            .size(20.dp).background(MaterialTheme.colorScheme.surface, CircleShape),
                        tint = weaveToneColor(WeaveStatusTone.CAUTION))
                }
                Text(label, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 6.dp),
                    translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ControlStatus(WeaveIcons.Layers, control.background)
                ControlStatus(WeaveIcons.Signal, control.metered)
                ControlStatus(WeaveIcons.Lock, control.offScreen)
            }
            if (control.damaged) Text(stringResource(R.string.ctl_damaged), color = weaveToneColor(WeaveStatusTone.CRITICAL),
                style = MaterialTheme.typography.bodySmall, translate = false)
            if (quotaText != null && periodLabel != null) Text(
                "$periodLabel · $quotaText", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
            if (limit != null) BoxWithConstraints(Modifier.fillMaxWidth()) {
                val reading = if (used == null) "— / $limit" else "$used / $limit"
                val stacked = maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.3f
                val style = MaterialTheme.typography.bodySmall.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr)
                if (meter == null || stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(reading, translate = false, style = style)
                        if (meter != null) WeaveMeterBar(meter.fraction, Modifier.fillMaxWidth().mirrorInRtl(),
                            weaveToneColor(meter.tone), height = 6.dp)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        WeaveMeterBar(meter.fraction, Modifier.weight(1f).mirrorInRtl(), weaveToneColor(meter.tone), height = 6.dp)
                        Text(reading, Modifier.fillMaxWidth(0.46f), translate = false, style = style,
                            textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlStatus(icon: ImageVector, active: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val background = if (active) Modifier.background(weaveSelectedColor(), CircleShape)
        else Modifier.border(1.dp, scheme.outlineVariant, CircleShape)
    Icon(icon, null, Modifier.size(28.dp).then(background).padding(5.dp),
        tint = if (active) weaveOnSelectedColor() else scheme.onSurfaceVariant.copy(alpha = 0.45f))
}

private const val MEGABYTE = 1L shl 20

/** Blank means no limit; null means the text is not a usable number. */
internal fun parseLimit(text: String): Long? {
    if (text.isBlank()) return 0
    return text.trim().toLongOrNull()?.takeIf { it in 1..AppControl.MAX_LIMIT / MEGABYTE }?.times(MEGABYTE)
}

@Composable
private fun ControlDialog(
    label: String, edit: ControlEdit, live: LiveControl?, name: (String) -> String, access: Boolean, onDismiss: () -> Unit, onRemove: () -> Unit, onSave: (AppControl) -> Unit,
) {
    val old = edit.control
    var offScreen by rememberSaveable(edit) { mutableStateOf(old.offScreen) }
    var metered by rememberSaveable(edit) { mutableStateOf(old.metered) }
    var limit by rememberSaveable(edit) { mutableStateOf(if (old.limitBytes > 0) maxOf(1, old.limitBytes / MEGABYTE).toString() else "") }
    var period by rememberSaveable(edit) { mutableStateOf(old.period) }
    var stop by rememberSaveable(edit) { mutableStateOf(old.stopAtLimit) }
    var background by rememberSaveable(edit) { mutableStateOf(old.background) }
    var wantsAccess by rememberSaveable(edit) { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(access, wantsAccess) {
        if (access && wantsAccess) {
            background = true
            wantsAccess = false
        }
    }
    val bytes = parseLimit(limit)
    val next = AppControl(old.packageName, offScreen, metered, background, bytes ?: 0, period, stop)
    WeaveFormSheet(
        onDismissRequest = onDismiss,
        title = { Text(label, translate = false) },
        confirmButton = {
            Button(onClick = { onSave(next) }, enabled = bytes != null && next.active, modifier = Modifier.testTag("control-save")) { Text("保存") }
        },
        dismissButton = {
            if (edit.existing) TextButton(onClick = onRemove, modifier = Modifier.testTag("control-remove")) {
                Text(stringResource(R.string.ctl_remove), translate = false)
            } else TextButton(onClick = onDismiss) { Text("取消") }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (live != null && live.refused > 0) Text(stringResource(R.string.ctl_refused, live.refused.toString()),
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false)
                Column(Modifier.testTag("control-offscreen")) { ControlSwitch(stringResource(R.string.ctl_offscreen), offScreen) { offScreen = it } }
                Column(Modifier.testTag("control-metered")) { ControlSwitch(stringResource(R.string.ctl_metered), metered) { metered = it } }
                Column(Modifier.testTag("control-background")) {
                    ControlSwitch(stringResource(R.string.ctl_background), background) { on ->
                        background = on && access
                        wantsAccess = on && !access
                    }
                }
                if (wantsAccess) {
                    Text(stringResource(R.string.ctl_access_need), style = MaterialTheme.typography.bodySmall, translate = false)
                    TextButton(onClick = { openUsageAccess(context) }, modifier = Modifier.testTag("control-access-open")) {
                        Text(stringResource(R.string.ctl_access_open), translate = false)
                    }
                }
                OutlinedTextField(
                    value = limit, onValueChange = { limit = it.take(12) }, singleLine = true, isError = bytes == null,
                    label = { Text(stringResource(R.string.ctl_limit), translate = false) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("control-limit"),
                )
                if (limit.isNotBlank()) {
                    ChoiceChips(LimitPeriod.entries, period, {
                        stringResource(if (it == LimitPeriod.DAY) R.string.ctl_day else R.string.ctl_month)
                    }) { period = it }
                    Column(Modifier.testTag("control-stop")) { ControlSwitch(stringResource(R.string.ctl_stop), stop) { stop = it } }
                }
                if (edit.mates.isNotEmpty()) Text(stringResource(R.string.ctl_shared, edit.mates.joinToString { name(it) }),
                    style = MaterialTheme.typography.bodySmall, translate = false)
                if (edit.mates.isNotEmpty() && background) Text(stringResource(R.string.ctl_shared_visible),
                    style = MaterialTheme.typography.bodySmall, translate = false)
            }
        },
    )
}
