package io.weave.client.ui

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.weave.client.R
import io.weave.client.core.hotspot.AccessState
import io.weave.client.core.hotspot.HotspotDevice
import io.weave.client.core.hotspot.HotspotProblem
import io.weave.client.core.hotspot.HotspotShare
import io.weave.client.core.hotspot.HotspotStage
import io.weave.client.core.hotspot.HotspotStatus
import io.weave.client.core.hotspot.HotspotWifi
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.HotspotSettings
import io.weave.client.data.HotspotStore
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
import io.weave.client.transfer.QrCodeGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_SITE = "https://shizuku.rikka.app/"
/** Until these are solved, only the next step is worth showing. */
private val NO_WAY_IN = setOf(HotspotProblem.NO_ACCESS, HotspotProblem.NOT_ALLOWED, HotspotProblem.UNSUPPORTED)
private val LIMITS = listOf(0L, 250_000L, 1_000_000L, 5_000_000L)

/** Where the page reads and changes the hotspot; tests pass their own. */
internal interface HotspotAccessPort {
    suspend fun settings(): HotspotSettings
    suspend fun save(settings: HotspotSettings)
    suspend fun status(action: String? = null, mac: String? = null, blocked: Boolean = false): HotspotStatus?
    fun reload()
}

private class LiveHotspotAccess(private val app: Context) : HotspotAccessPort {
    private val store = HotspotStore(app)
    override suspend fun settings() = withContext(Dispatchers.IO) { store.read() }
    override suspend fun save(settings: HotspotSettings) = withContext(Dispatchers.IO) { store.write(settings) }
    override suspend fun status(action: String?, mac: String?, blocked: Boolean) = CoreClient.hotspot(action, mac, blocked)
    override fun reload() { WeaveVpnService.reloadAfterSave(app) }
}

@Stable
internal class HotspotPageState(private val port: HotspotAccessPort, private val scope: CoroutineScope) {
    var settings by mutableStateOf<HotspotSettings?>(null)
        private set
    var status by mutableStateOf<HotspotStatus?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var blockFailed by mutableStateOf(false)
        private set
    var choosingExit by mutableStateOf(false)
    private var busy = false

    suspend fun watch(connected: Boolean) {
        if (settings == null) settings = port.settings()
        if (!connected) {
            status = null
            return
        }
        while (true) {
            if (!busy) status = port.status()
            delay(1_000)
        }
    }

    private fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        blockFailed = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    fun ask(action: String) = run { status = port.status(action) }

    fun enable(on: Boolean) = run {
        val next = (settings ?: return@run).copy(enabled = on)
        port.save(next)
        settings = next
        status = port.status(if (on) "turn_on" else "refresh")
    }

    fun limit(bytes: Long) = run {
        val next = (settings ?: return@run).copy(limit = bytes)
        port.save(next)
        settings = next
        status = port.status("refresh")
    }

    fun exit(node: NodeRef?, groupId: String?) = run {
        val next = (settings ?: return@run).copy(node = node, groupId = groupId)
        port.save(next)
        settings = next
        port.reload()
    }

    fun block(mac: String, blocked: Boolean) = run {
        status = port.status("block", mac, blocked)
        blockFailed = status?.wifi?.blocked.orEmpty().contains(mac) != blocked
    }
}

@Composable
internal fun rememberHotspotPageState(port: HotspotAccessPort? = null): HotspotPageState {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember(app, port) { HotspotPageState(port ?: LiveHotspotAccess(app), scope) }
}

/** The payload that camera apps on Android and iOS understand. */
internal fun wifiJoinCode(wifi: HotspotWifi): String {
    fun escape(text: String) = text.replace(Regex("""([\\;,:"])"""), """\\$1""")
    val secret = wifi.passphrase
    return if (secret.isNullOrEmpty()) "WIFI:T:nopass;S:${escape(wifi.ssid)};;"
    else "WIFI:T:WPA;S:${escape(wifi.ssid)};P:${escape(secret)};;"
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.hotspotSharePage(
    state: HotspotPageState,
    connected: Boolean,
    supported: Boolean = HotspotShare.supported,
    exitLabel: @Composable (HotspotSettings) -> String,
) {
    if (!supported) {
        item { WeaveStatusPill(stringResource(R.string.hs_android13), WeaveStatusTone.NEUTRAL, translate = false) }
        return
    }
    val settings = state.settings ?: return
    val status = state.status
    val on = status?.stage == HotspotStage.ON
    item {
        Row(
            Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("hotspot-switch")
                .toggleable(settings.enabled, role = Role.Switch, onValueChange = state::enable),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.hs_switch), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, translate = false)
            WeaveSwitch(settings.enabled, onCheckedChange = null)
        }
    }
    item { HotspotState(state, settings, status, connected) }
    if (settings.enabled && connected && status?.problem !in NO_WAY_IN) {
        if (on) status?.wifi?.let { wifi -> item { HotspotJoin(wifi) } }
        item {
            WeaveActionRow(
                Icons.Rounded.Public, rememberAppOwnedCopy()("出口"), { state.choosingExit = true },
                supporting = exitLabel(settings), translateSupporting = false,
            )
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.hs_limit), fontWeight = FontWeight.SemiBold, translate = false)
                val format = rememberByteFormat()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (LIMITS + settings.limit).distinct().sorted().forEach { limit ->
                        FilterChip(settings.limit == limit, { state.limit(limit) }, {
                            Text(if (limit == 0L) stringResource(R.string.hs_unlimited) else format(limit) + "/s", translate = false)
                        })
                    }
                }
            }
        }
        if (on) {
            val blocked = status?.wifi?.blocked.orEmpty()
            // Android keeps a blocked device in its list until the address lease ends.
            val devices = status?.devices.orEmpty().filter { it.mac !in blocked }
            item { HotspotTotals(devices.size, status?.upload ?: 0, status?.download ?: 0) }
            if (state.blockFailed) item {
                Text(stringResource(R.string.hs_block_failed), color = MaterialTheme.colorScheme.error, translate = false)
            }
            items(devices, key = HotspotDevice::mac) { device ->
                HotspotRow(device.name ?: device.mac, device.address, stringResource(R.string.hs_block)) { state.block(device.mac, true) }
            }
            if (blocked.isNotEmpty()) {
                item { Text(stringResource(R.string.hs_blocked), fontWeight = FontWeight.SemiBold, translate = false) }
                items(blocked, key = { "blocked.$it" }) { mac ->
                    HotspotRow(mac, null, stringResource(R.string.hs_unblock)) { state.block(mac, false) }
                }
            }
        }
    }
}

@Composable
private fun rememberByteFormat(): (Long) -> String {
    val context = LocalContext.current
    val configuration = LocalResources.current.configuration
    // Byte units follow the app language, not the process default locale.
    val localized = remember(context, configuration) { context.createConfigurationContext(configuration) }
    return remember(localized) { { bytes -> Formatter.formatShortFileSize(localized, bytes) } }
}

@Composable
private fun HotspotState(state: HotspotPageState, settings: HotspotSettings, status: HotspotStatus?, connected: Boolean) {
    val context = LocalContext.current
    val problem = status?.problem
    val (message, tone) = when {
        !settings.enabled -> stringResource(R.string.share_off) to WeaveStatusTone.NEUTRAL
        !connected -> stringResource(R.string.share_connect_first) to WeaveStatusTone.CAUTION
        status == null -> stringResource(R.string.hs_starting) to WeaveStatusTone.NEUTRAL
        problem != null -> when (problem) {
            HotspotProblem.NO_ACCESS -> stringResource(R.string.hs_no_access)
            HotspotProblem.NOT_ALLOWED -> stringResource(R.string.hs_not_allowed)
            HotspotProblem.UNSUPPORTED -> stringResource(R.string.hs_unsupported)
            HotspotProblem.HOTSPOT_FAILED -> stringResource(R.string.hs_failed, status.code)
            HotspotProblem.BYPASSED -> stringResource(R.string.hs_bypassed)
            HotspotProblem.STUCK -> stringResource(R.string.hs_stuck)
            HotspotProblem.HELPER_LOST -> stringResource(R.string.hs_lost)
            HotspotProblem.CORE -> stringResource(R.string.hs_core)
        } to WeaveStatusTone.CAUTION
        status.stage == HotspotStage.ON -> stringResource(R.string.hs_on) to WeaveStatusTone.POSITIVE
        status.stage == HotspotStage.READY -> stringResource(R.string.hs_ready) to WeaveStatusTone.NEUTRAL
        else -> stringResource(R.string.hs_starting) to WeaveStatusTone.PROGRESS
    }
    val starting = settings.enabled && connected && problem == null && status?.stage != HotspotStage.ON && status?.stage != HotspotStage.READY
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WeaveStatusPill(message, tone, inProgress = starting, translate = false)
        if (settings.enabled && connected) ShareFlowStrip(shareFlowStage(
            enabled = true, active = status?.stage == HotspotStage.ON, addressReady = true, devices = status?.devices?.size ?: 0,
        ))
        if (state.failed) Text("请求失败", color = MaterialTheme.colorScheme.error)
        if (settings.enabled && connected && status != null) when {
            problem == HotspotProblem.NO_ACCESS || problem == HotspotProblem.HELPER_LOST && status.access == AccessState.NONE -> {
                val launch = remember(status) { context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) }
                Button({
                    runCatching { context.startActivity(launch ?: Intent(Intent.ACTION_VIEW, SHIZUKU_SITE.toUri())) }
                }) { Text(stringResource(if (launch != null) R.string.hs_open_shizuku else R.string.hs_get_shizuku), translate = false) }
            }
            problem == HotspotProblem.NOT_ALLOWED && status.access == AccessState.SHIZUKU_ASK ->
                Button({ state.ask("ask") }) { Text(stringResource(R.string.hs_allow), translate = false) }
            status.stage == HotspotStage.READY ->
                Button({ state.ask("turn_on") }) { Text(stringResource(R.string.hs_turn_on), translate = false) }
            problem != null && problem != HotspotProblem.UNSUPPORTED ->
                Button({ state.ask("turn_on") }) { Text(stringResource(R.string.hs_retry), translate = false) }
        }
    }
}

@Composable
private fun HotspotJoin(wifi: HotspotWifi) {
    val payload = remember(wifi.ssid, wifi.passphrase) { wifiJoinCode(wifi) }
    var code by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(payload) {
        code = withContext(Dispatchers.Default) { QrCodeGenerator.create(payload).asImageBitmap() }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
            code?.let { Image(it, localizedContentDescription("二维码"), Modifier.size(200.dp)) }
        }
        ShareCopyRow(stringResource(R.string.hs_network), wifi.ssid)
        if (wifi.passphrase.isNullOrEmpty()) {
            Text(stringResource(R.string.hs_open), color = MaterialTheme.colorScheme.error, translate = false)
        } else ShareCopyRow(rememberAppOwnedCopy()("密码"), wifi.passphrase, monospace = true)
    }
}

@Composable
private fun HotspotTotals(count: Int, upload: Long, download: Long) {
    val format = rememberByteFormat()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.share_devices), fontWeight = FontWeight.SemiBold, translate = false)
        WeaveCountBadge(count.toString(), translate = false)
        Text("↑ ${format(upload)} · ↓ ${format(download)}", Modifier.weight(1f), translate = false,
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun HotspotRow(title: String, detail: String?, action: String, onAction: () -> Unit) {
    Surface(shape = WeaveRowShape, color = weaveToneContainer(WeaveStatusTone.NEUTRAL)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.Smartphone, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(title, translate = false, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                detail?.let {
                    Text(it, translate = false, style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onAction) { Text(action, translate = false) }
        }
    }
}

@Composable
internal fun HotspotExitDialog(
    current: HotspotSettings, nodes: List<ProxyNode>, groups: List<CustomProxyGroup>,
    onDismiss: () -> Unit, onSelect: (NodeRef?, String?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val matching = rememberNodeChoices(nodes, query.trim())
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("出口", fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.heightIn(max = 490.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    OutlinedTextField(query, { query = boundedSearchInput(it, 100) }, label = { Text("搜索节点") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                item {
                    WeaveChoiceRow(stringResource(R.string.hs_follow), current.node == null && current.groupId == null,
                        { onSelect(null, null) }, translateTitle = false)
                }
                items(groups, key = { "group.${it.id}" }) { group ->
                    WeaveChoiceRow(group.name, current.groupId == group.id, { onSelect(null, group.id) },
                        supporting = "策略组", translateTitle = false)
                }
                if (matching == null) item { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                items(matching.orEmpty(), key = { "${it.subscriptionId}/${it.id}" }) { node ->
                    val reference = NodeRef(node.subscriptionId, node.id)
                    WeaveChoiceRow(remember(node.name) { NodeDisplayName.core(node.name) }, current.node == reference,
                        { onSelect(reference, null) }, translateTitle = false)
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("取消") } },
    )
}
