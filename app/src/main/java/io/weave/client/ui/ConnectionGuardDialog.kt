package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.weave.client.R
import io.weave.client.core.vpn.*
import io.weave.client.domain.ConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ConnectionGuardDialog(
    boot: Boolean,
    reducedMotion: Boolean,
    onBoot: (Boolean) -> Unit,
    onVpn: () -> Unit,
    onClose: () -> Unit,
    readDevice: (suspend () -> GuardDevice)? = null,
    requestNotifications: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    var device by remember { mutableStateOf(GuardDevice()) }
    var lockdown by remember { mutableStateOf<Boolean?>(null) }
    var manualExpansion by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var unavailable by rememberSaveable { mutableStateOf(false) }
    var allInterruptions by rememberSaveable { mutableStateOf(false) }
    val guide = remember { backgroundGuide(Build.MANUFACTURER, Build.BRAND) }
    LaunchedEffect(lifecycle, runtime.state, runtime.pathStatus, runtime.systemAlwaysOn) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // The system settings may have changed while Weave was in the background.
            // Keep the historical interruption, but do not present the previous live checks as current.
            device = device.copy(restricted = null, idleExempt = null)
            device = readDevice?.invoke() ?: withContext(Dispatchers.IO) { GuardDevice.read(context.applicationContext) }
            lockdown = SystemVpnProtection.lockdownEnabled()
        }
    }
    fun settings(battery: Boolean) {
        val app = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        val choices = if (battery) listOf(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), app) else listOf(app)
        for (intent in choices) {
            try {
                context.startActivity(intent)
                unavailable = false
                return
            } catch (_: ActivityNotFoundException) {
                // Some vendor settings apps omit the standard battery screen.
            } catch (_: SecurityException) {
                // A managed profile may restrict access to settings.
            }
        }
        unavailable = true
    }

    val live = runtime.state == ConnectionState.CONNECTED
    val always = runtime.systemAlwaysOn.takeIf { live }
    val restricted = device.restricted == true
    val expanded = manualExpansion ?: (restricted || device.interruptions.firstOrNull()?.reason == Interruption.MEMORY)
    val colors = MaterialTheme.colorScheme
    val ink = when {
        restricted -> colors.error
        always == true && lockdown == true -> colors.tertiary
        else -> colors.primary
    }
    WeavePage(
        title = stringResource(R.string.guard_title), translateTitle = false, onDismiss = onClose,
        subtitle = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} · Android ${Build.VERSION.RELEASE}",
        modifier = Modifier.testTag("guard-dialog"), secure = true,
    ) {
        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
            GuardShield(ink, live && !reducedMotion && homeMotionAllowed(), always == true && lockdown == true)
        }
        GuardRow(R.string.guard_always, when (always) {
            true -> if (lockdown == true) R.string.guard_block else R.string.guard_enabled
            false -> R.string.guard_off
            null -> R.string.guard_check
        }, onClick = onVpn)
        GuardRow(R.string.guard_bg, when (device.restricted) {
            true -> R.string.guard_limited
            false -> R.string.guard_clear
            null -> R.string.guard_check
        }, alert = restricted) { settings(false) }
        GuardRow(R.string.guard_battery, when (device.idleExempt) {
            true -> R.string.guard_exempt
            false -> R.string.guard_managed
            null -> R.string.guard_check
        }, modifier = Modifier.testTag("guard-battery")) { settings(true) }
        GuardSwitchRow(
            localizedContentDescription("重启解锁后尝试重连"), boot, onBoot,
            modifier = Modifier.testTag("guard-boot"),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) TrustedPauseSetting(always == true || runtime.systemManagedSession)
        if (requestNotifications != null) NewAppReminderSwitch(requestNotifications)
        if (device.interruptions.isNotEmpty()) {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = .45f))
            Spacer(Modifier.height(12.dp))
            InterruptionList(device.interruptions, allInterruptions) { allInterruptions = true }
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
            .clickable(role = Role.Button) { manualExpansion = !expanded }.testTag("guard-guide")
            .background(ink.copy(alpha = .075f)).padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.guard_guide), Modifier.weight(1f), color = ink)
                Icon(if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                    null, Modifier.size(20.dp), tint = ink)
            }
            if (expanded) {
                Text(stringResource(when (guide) {
                    BackgroundGuide.VIVO -> R.string.guard_vivo
                    BackgroundGuide.XIAOMI -> R.string.guard_xiaomi
                    BackgroundGuide.OPPO -> R.string.guard_oppo
                    BackgroundGuide.HUAWEI -> R.string.guard_huawei
                    BackgroundGuide.SAMSUNG -> R.string.guard_samsung
                    BackgroundGuide.ANDROID -> R.string.guard_android
                }), Modifier.padding(top = 10.dp), color = colors.onSurface)
                Text(stringResource(R.string.guard_limits), Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (unavailable) Text(stringResource(R.string.guard_no_settings), color = colors.error)
    }
}

@Composable
internal fun GuardSwitchRow(
    title: String, checked: Boolean, onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, supporting: String? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, translate = false)
            if (!supporting.isNullOrBlank()) Text(
                supporting, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, translate = false,
            )
        }
        WeaveSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** The newest few; the rest on request, so the settings below stay in reach. */
@Composable
private fun InterruptionList(events: List<GuardEvent>, all: Boolean, onAll: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val locale = androidx.compose.ui.platform.LocalResources.current.configuration.locales[0]
    val format = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
    Text(stringResource(R.string.guard_last), style = MaterialTheme.typography.labelSmall, translate = false)
    Column(Modifier.padding(top = 4.dp, bottom = 8.dp).testTag("guard-history")) {
        for (event in if (all) events else events.take(SHOWN_INTERRUPTIONS)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Canvas(Modifier.width(22.dp).fillMaxHeight()) {
                    val dot = Offset(size.width / 2, 16.dp.toPx())
                    drawLine(colors.outlineVariant, Offset(dot.x, 0f), Offset(dot.x, size.height), 1.dp.toPx())
                    drawCircle(if (event.method == null) colors.outline else colors.primary, 4.dp.toPx(), dot)
                }
                Column(Modifier.weight(1f).padding(vertical = 5.dp)) {
                    Text(stringResource(when (event.reason) {
                        Interruption.MEMORY -> R.string.guard_memory
                        Interruption.CRASH -> R.string.guard_crash
                        Interruption.SYSTEM_STOP -> R.string.guard_stop
                        Interruption.NETWORK -> R.string.guard_network
                        Interruption.REVOKED -> R.string.guard_revoked
                        Interruption.UNKNOWN -> R.string.guard_unknown
                    }), color = colors.onSurface, translate = false)
                    val recovery = event.method?.let {
                        stringResource(when (it) {
                            RecoveryMethod.NETWORK -> R.string.guard_path
                            RecoveryMethod.AUTOMATIC -> R.string.guard_auto
                            RecoveryMethod.MANUAL -> R.string.guard_manual
                        })
                    }
                    val duration = event.duration?.let(::elapsedText) ?: stringResource(R.string.library_unknown)
                    Text(listOfNotNull(event.time.takeIf { it > 0 }?.let { format.format(Date(it)) }, duration, recovery).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                        color = colors.onSurfaceVariant, translate = false)
                }
            }
        }
        if (!all && events.size > SHOWN_INTERRUPTIONS) TextButton(onClick = onAll, modifier = Modifier.testTag("guard-history-all")) {
            Text(stringResource(R.string.guard_all, events.size), translate = false)
        }
    }
}

private const val SHOWN_INTERRUPTIONS = 3

@Composable
private fun GuardRow(
    title: Int, value: Int, alert: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget)
        .clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f).padding(end = 8.dp), color = colors.onSurface)
        Text(stringResource(value), Modifier.widthIn(max = 128.dp), style = MaterialTheme.typography.labelMedium,
            color = if (alert) colors.error else colors.onSurfaceVariant)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp))
    }
}

@Composable
private fun GuardShield(ink: Color, animated: Boolean, closed: Boolean) {
    val phase = if (animated) rememberInfiniteTransition(label = "silk").animateFloat(
        0f, 1f, infiniteRepeatable(tween(3400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breath",
    ) else null
    val secondary = MaterialTheme.colorScheme.tertiary
    val path = remember { Path() }
    Canvas(Modifier.size(112.dp)) {
        val t = phase?.value ?: .48f
        val w = size.minDimension
        repeat(9) { i ->
            val p = i / 8f
            val x = (.405f - p * .14f) * w
            val y = (.22f + p * .11f) * w
            val bottom = (.93f - p * .17f) * w
            val bend = (.32f + p * .09f + .022f * t) * w
            path.reset()
            for (side in 0..1) {
                val sign = if (side == 0) -1f else 1f
                val edge = w / 2 + sign * x
                val control = w / 2 + sign * bend
                path.moveTo(w / 2, bottom)
                path.cubicTo(control, .79f * w, edge, .51f * w, edge, y)
                path.quadraticTo(w / 2 + sign * .17f * w, (.19f + .13f * p) * w,
                    w / 2 + (if (closed) 0f else .022f * w * sign), (.05f + .18f * p) * w)
            }
            drawPath(path, androidx.compose.ui.graphics.lerp(ink, secondary, p),
                alpha = .52f + .35f * t, style = Stroke(.68.dp.toPx()))
        }
        // A continuous figure eight, with the same crossover as the connection page.
        for (side in 0..1) {
            val sign = if (side == 0) -1f else 1f
            val mid = .485f * w
            val edge = (.5f + sign * .227f) * w
            val control = (.5f + sign * .11f) * w
            val rise = (.133f + t * .024f) * w
            path.reset()
            path.moveTo(w / 2, mid)
            path.cubicTo(control, mid - rise, edge, mid - rise, edge, mid)
            path.cubicTo(edge, mid + rise, control, mid + rise, w / 2, mid)
            drawPath(path, if (side == 0) ink else secondary, style = Stroke(1.6.dp.toPx()))
        }
    }
}

@Composable
private fun NewAppReminderSwitch(request: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(context) {
        enabled = withContext(Dispatchers.IO) { io.weave.client.apps.NewAppReminders.enabled(context) }
    }
    ControlSwitch(stringResource(R.string.rule_new_apps), enabled == true, enabled != null && !busy) { on ->
        busy = true
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { io.weave.client.apps.NewAppReminders.set(context, on) }.isSuccess
            }
            error = !saved
            busy = false
            if (saved) {
                enabled = on
                if (on && !context.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()) request()
            }
        }
    }
    if (error || enabled == true) Text(stringResource(if (error) R.string.net_error else R.string.rule_new_apps_scope),
        translate = false, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
