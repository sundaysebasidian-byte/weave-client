package io.weave.client.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.SharedDeviceSnapshot
import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.core.hotspot.HotspotShare
import io.weave.client.core.vpn.HotspotObservation
import io.weave.client.core.vpn.HotspotState
import io.weave.client.core.vpn.observeHotspotShare
import io.weave.client.core.vpn.LanProxyAddresses
import io.weave.client.core.vpn.TrustedWifiLink
import io.weave.client.core.vpn.TrustedWifiWatcher
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.core.vpn.trustedShareLink
import io.weave.client.data.LanShareGrantStore
import io.weave.client.data.TrustedLanPolicy
import io.weave.client.data.TrustedLanStore
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.transfer.QrCodeGenerator
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanProxySharingDialog(
    enabled: Boolean,
    credentials: Pair<String, String>?,
    onToggle: (Boolean) -> Unit,
    onReveal: () -> Unit,
    onHideCredentials: () -> Unit = {},
    onDismiss: () -> Unit,
    nodes: List<ProxyNode> = emptyList(),
    groups: List<CustomProxyGroup> = emptyList(),
    hotspotPort: HotspotAccessPort? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val api = remember(app) { CoreApi(app) }
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val connected = runtime.state == ConnectionState.CONNECTED
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val scope = rememberCoroutineScope()
    val copy = rememberAppOwnedCopy()
    var page by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(if (HotspotShare.supported) HOTSPOT_PAGE else 0) }
    val direct = rememberHotspotPageState(hotspotPort)
    LaunchedEffect(foreground, connected, page) {
        if (foreground && page == HOTSPOT_PAGE) direct.watch(connected)
    }

    val trustStore = remember(app) { TrustedLanStore(app) }
    var trust by remember { mutableStateOf(TrustedLanPolicy(true)) }
    var trustsLoaded by remember { mutableStateOf(false) }
    var links by remember { mutableStateOf<List<TrustedWifiLink>>(emptyList()) }
    var locationGranted by remember { mutableStateOf(hasWifiIdentityPermission(context)) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        locationGranted = hasWifiIdentityPermission(context)
    }
    LaunchedEffect(foreground) {
        locationGranted = hasWifiIdentityPermission(context)
        if (foreground) {
            trust = withContext(Dispatchers.IO) { runCatching(trustStore::policy).getOrDefault(TrustedLanPolicy(true)) }
            trustsLoaded = true
        }
    }
    DisposableEffect(foreground, locationGranted, app) {
        var observing = true
        val watcher = if (foreground && locationGranted) {
            TrustedWifiWatcher(app.getSystemService(ConnectivityManager::class.java)) { found ->
                scope.launch { if (observing) links = found }
            }.also { runCatching(it::start) }
        } else null
        onDispose {
            observing = false
            watcher?.close()
            links = emptyList()
        }
    }
    var hotspot by remember { mutableStateOf(HotspotObservation(HotspotState.CHECKING)) }
    DisposableEffect(foreground, trust.hotspotOnly, app) {
        var observing = true
        val watcher = if (foreground && trust.hotspotOnly) observeHotspotShare(app) { found ->
            scope.launch { if (observing) hotspot = found }
        } else null
        onDispose { observing = false; watcher?.close(); hotspot = HotspotObservation(HotspotState.CHECKING) }
    }
    val trustedLink = if (trust.hotspotOnly) hotspot.binding else trustedShareLink(trust.wifi, links)
    val active = foreground && enabled && connected && (!trust.restricted || trustedLink != null)
    var addresses by remember { mutableStateOf(emptyList<String>()) }
    var selectedAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var protocol by rememberSaveable { mutableStateOf("socks5") }
    val devicePage = remember(active, trustedLink, page, runtime.revision) { Any() }
    var deviceSnapshot by remember(devicePage) { mutableStateOf<SharedDeviceSnapshot?>(null) }
    val devices = deviceSnapshot?.devices
    var failed by remember { mutableStateOf(false) }
    var disconnecting by remember(devicePage) { mutableStateOf(false) }
    var disconnectFailed by remember(devicePage) { mutableStateOf(false) }
    var disconnectJob by remember(devicePage) { mutableStateOf<Job?>(null) }
    DisposableEffect(devicePage) { onDispose { disconnectJob?.cancel() } }
    var managingHotspot by remember { mutableStateOf(false) }
    var grantAddress by remember { mutableStateOf<String?>(null) }

    var grantLabels by remember { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(active, grantAddress) {
        grantLabels = emptyMap()
        if (active && grantAddress == null) {
            grantLabels = withContext(Dispatchers.IO) {
                try {
                    LanShareGrantStore(app).activeLabels()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyMap()
                }
            }
        }
    }

    LaunchedEffect(active, trustedLink) {
        addresses = emptyList()
        selectedAddress = null
        if (!active) return@LaunchedEffect
        trustedLink?.let { addresses = it.addresses; return@LaunchedEffect }
        while (true) {
            addresses = withContext(Dispatchers.IO) {
                runCatching { LanProxyAddresses.current(app) }.getOrDefault(emptyList())
            }
            delay(4_500)
        }
    }
    var deviceReadFailed by remember(devicePage) { mutableStateOf(false) }
    LaunchedEffect(devicePage) {
        if (!active || page != 1) return@LaunchedEffect
        while (true) {
            deviceSnapshot = try {
                api.sharedDeviceSnapshot().also { deviceReadFailed = false }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                deviceReadFailed = true
                null
            }
            delay(1_500)
        }
    }
    val selectableAddresses = if (trust.restricted) trustedLink?.addresses.orEmpty() else addresses
    val address = selectedAddress?.takeIf { it in selectableAddresses } ?: selectableAddresses.firstOrNull()
    LaunchedEffect(active, address, page) {
        val reloading = enabled && foreground && runtime.state == ConnectionState.CONNECTING
        if (!reloading && (!active || address == null || grantAddress != address)) grantAddress = null
        onHideCredentials()
    }
    val qrPayload = if (page == 0 && !trust.hotspotOnly && active && address != null && credentials != null) {
        remember(address, credentials, protocol) { sharePayload(address, credentials, protocol) }
    } else null
    var qr by remember { mutableStateOf<Pair<String, androidx.compose.ui.graphics.ImageBitmap>?>(null) }
    LaunchedEffect(qrPayload) {
        qr = null
        if (qrPayload != null) {
            qr = qrPayload to withContext(Dispatchers.Default) { QrCodeGenerator.create(qrPayload).asImageBitmap() }
        }
    }
    WeaveDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Weave Share", translate = false, fontWeight = FontWeight.Bold) },
        text = {
            DialogNoticeHost {
                Column {
                    WeaveSegmentedTabs(
                        listOf(stringResource(R.string.hs_tab), stringResource(R.string.hs_proxy_tab), stringResource(R.string.share_devices)),
                        page - HOTSPOT_PAGE, { page = it + HOTSPOT_PAGE }, testTags = listOf("share-hotspot", "share-pair", "share-devices"),
                    )
                    LazyColumn(state = androidx.compose.runtime.key(page) { androidx.compose.foundation.lazy.rememberLazyListState() },
                        modifier = Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        if (page == HOTSPOT_PAGE) {
                            hotspotSharePage(direct, connected) { settings ->
                                if (settings.node == null && settings.groupId == null) stringResource(R.string.hs_follow)
                                else {
                                    val names = remember(settings.node, nodes) { routeNodeNames(nodes, listOfNotNull(settings.node)) }
                                    grantExitLabel(settings.groupId, settings.node, names, remember(groups) { groups.associate { it.id to it.name } }, copy)
                                }
                            }
                            return@LazyColumn
                        }
                        item {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = WeaveUiTokens.minTouchTarget)
                                    .toggleable(value = enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onToggle),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("开启共享", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                WeaveSwitch(enabled, onCheckedChange = null)
                            }
                        }
                        item {
                            val status = when {
                                !enabled -> R.string.share_off
                                !connected -> R.string.share_connect_first
                                !trustsLoaded -> R.string.local_link_reading
                                trust.hotspotOnly && trustedLink == null -> when (hotspot.state) {
                                    HotspotState.UNSUPPORTED -> R.string.share_hotspot_requires_android16
                                    HotspotState.UNAVAILABLE -> R.string.share_hotspot_unavailable
                                    HotspotState.CHECKING -> R.string.local_link_reading
                                    HotspotState.WAITING_FOR_ADDRESS -> R.string.share_wait_ip
                                    else -> R.string.share_hotspot_wait
                                }
                                trust.restricted && trustedLink == null -> R.string.share_wait_trust
                                address == null -> R.string.share_wait_ip
                                else -> R.string.share_address_ready
                            }
                            val tone = when (status) {
                                R.string.share_address_ready -> WeaveStatusTone.PROGRESS
                                R.string.share_off, R.string.local_link_reading -> WeaveStatusTone.NEUTRAL
                                else -> WeaveStatusTone.CAUTION
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                WeaveStatusPill(stringResource(status), tone, inProgress = status == R.string.local_link_reading, translate = false)
                                if (page == 1) devices?.takeIf { deviceSnapshot?.complete == true }?.let { observed ->
                                    ShareFlowStrip(shareFlowStage(enabled, active, address != null, observed.size))
                                }
                                if (failed) Text("请求失败", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        if (page == 0 && Build.VERSION.SDK_INT >= 36 && trustsLoaded && !enabled && !trust.restricted) item {
                            androidx.compose.material3.Button(onClick = {
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { trustStore.pinHotspot() }
                                        trust = TrustedLanPolicy(true, hotspotOnly = true)
                                        onToggle(true)
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { failed = true }
                                }
                            }) { Text(stringResource(R.string.share_hotspot_start), translate = false) }
                        }
                        if (page == 0) item {
                            Text(stringResource(if (trust.hotspotOnly) R.string.share_hotspot_guide else R.string.guide_share), translate = false, style = MaterialTheme.typography.bodySmall)
                        }
                        if (page == 0 && enabled) {
                            item {
                                if (connected && !trust.restricted && addresses.isEmpty()) {
                                    Text("在手机 Wi-Fi 详情查看 IP。使用热点时，可在接收端查看网关地址。", fontSize = 12.sp)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    selectableAddresses.forEach { candidate ->
                                        FilterChip(
                                            selected = candidate == address,
                                            onClick = { selectedAddress = candidate },
                                            label = { Text(candidate, translate = false, fontFamily = FontFamily.Monospace) },
                                        )
                                    }
                                }
                                if (address != null) {
                                    val host = if (':' in address) "[$address]" else address
                                    Spacer(Modifier.height(6.dp))
                                    ShareCopyRow(
                                        stringResource(R.string.share_address_label),
                                        "$host:${if (trust.hotspotOnly) LanShareGrantStore.PORT else MihomoConfigAssembler.MIXED_PORT}",
                                        monospace = true,
                                    )
                                }
                                Text("Mixed · HTTP / SOCKS5", translate = false, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (active && address != null) {
                                    TextButton(onClick = { grantAddress = address }) { Text(if (trust.hotspotOnly) stringResource(if (page == 0) R.string.share_pair_device else R.string.share_manage_devices) else copy("临时授权"), translate = false) }
                                }
                                if (!trust.hotspotOnly && active && address != null && credentials == null) {
                                    androidx.compose.material3.Button(onClick = onReveal) {
                                        Text(stringResource(R.string.share_show_pairing), translate = false)
                                    }
                                } else if (!trust.hotspotOnly && active && address != null && credentials != null) {
                                    TextButton(onClick = onHideCredentials) { Text(stringResource(R.string.share_hide_pairing), translate = false) }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (protocol == GUIDE) ShareCopyRow(stringResource(R.string.sg_page), qrPayload.orEmpty(), monospace = true) else {
                                            ShareCopyRow(copy("用户名"), credentials.first)
                                            ShareCopyRow(copy("密码"), credentials.second, monospace = true)
                                        }
                                    }
                                    if (qrPayload != null) {
                                        if (protocol == GUIDE) Text(stringResource(R.string.sg_scan), translate = false)
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            listOf("http" to "HTTP", "socks5" to "SOCKS5", GUIDE to stringResource(R.string.sg_page)).forEach { (scheme, label) ->
                                                FilterChip(protocol == scheme, { protocol = scheme }, {
                                                    Text(label, translate = false)
                                                })
                                            }
                                        }
                                        qr?.takeIf { it.first == qrPayload }?.let {
                                            Image(it.second, localizedContentDescription("二维码"), Modifier.size(180.dp).padding(4.dp))
                                        }
                                    }
                                }
                                Text(
                                    stringResource(R.string.share_credentials_warning),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        if (page == 0 && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) item {
                            Text(stringResource(R.string.share_trust_api), translate = false)
                        }
                        if (page == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && trustsLoaded) {
                            item {
                                if (trust.restricted) {
                                    Text(if (trust.hotspotOnly) stringResource(R.string.share_hotspot_scope) else trust.wifi?.ssid ?: copy("可信 Wi-Fi"), translate = false)
                                    TextButton(enabled = !enabled, onClick = {
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) { trustStore.clear() }
                                                trust = TrustedLanPolicy(false)
                                                if (enabled) WeaveVpnService.reloadAfterSave(app)
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                failed = true
                                            }
                                        }
                                    }) { Text(if (trust.hotspotOnly) stringResource(R.string.share_hotspot_remove) else copy("移除可信 Wi-Fi"), translate = false) }
                                } else {
                                    val currentWifi = links.singleOrNull()?.id
                                    TextButton(enabled = !locationGranted || currentWifi != null, onClick = {
                                        if (!locationGranted) permissions.launch(arrayOf(
                                            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
                                        ))
                                        else currentWifi?.let { id ->
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) { trustStore.pin(id) }
                                                    trust = TrustedLanPolicy(true, id)
                                                    if (enabled) WeaveVpnService.reloadAfterSave(app)
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    failed = true
                                                }
                                            }
                                        }
                                    }) { Text("仅在此 Wi-Fi 共享") }
                                }
                            }
                        }
                        if (page == 1 && trustsLoaded && trust.hotspotOnly) item {
                            TextButton(onClick = { managingHotspot = true }) {
                                Text(stringResource(R.string.share_manage_devices), translate = false)
                            }
                        }
                        if (page == 1 && active) {
                            if (address != null && !trust.hotspotOnly) item {
                                TextButton(onClick = { grantAddress = address }) { Text(copy("临时授权"), translate = false) }
                            }
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("实时连接", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                        devices?.takeIf { it.isNotEmpty() && deviceSnapshot?.complete == true }?.let {
                                            WeaveCountBadge(it.size.toString(), translate = false)
                                        }
                                    }
                                    if (deviceReadFailed || disconnectFailed) Text("请求失败", color = MaterialTheme.colorScheme.error)
                                    if (deviceSnapshot?.complete == false) Text(stringResource(R.string.share_observation_incomplete), translate = false,
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    else if (!devices.isNullOrEmpty()) Text(stringResource(R.string.share_counter_scope), translate = false,
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (devices?.isEmpty() == true && deviceSnapshot?.complete == true) Text("暂无连接")
                                    if (!deviceReadFailed && devices == null) Text("等待连接数据")
                                    val configuration = LocalResources.current.configuration
                                    val formatContext = remember(context, configuration) { context.createConfigurationContext(configuration) }
                                    devices?.takeIf { it.size > 1 && deviceSnapshot?.complete == true }?.let { list ->
                                        ShareTrafficBar(
                                            list.filter { it.downloadComplete }.map { device ->
                                                (device.key.grantUser?.let(grantLabels::get) ?: device.address) to device.downloaded
                                            },
                                        ) { Formatter.formatShortFileSize(formatContext, it) }
                                    }
                                }
                            }
                            items(devices.orEmpty(), key = { it.key.listKey }) { device ->
                                androidx.compose.material3.Surface(shape = WeaveRowShape, color = weaveToneContainer(WeaveStatusTone.NEUTRAL)) {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        val source = listOfNotNull(device.key.grantUser?.let(grantLabels::get), device.address,
                                            device.key.grantLabel).joinToString(" · ")
                                        Text(source, translate = false, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        WeaveHopChain(listOf("Weave") + device.exits.ifEmpty { listOf("—") })
                                        if (deviceSnapshot?.complete == true) {
                                            val configuration = LocalResources.current.configuration
                                            val formatContext = remember(context, configuration) { context.createConfigurationContext(configuration) }
                                            val up = if (device.uploadComplete) Formatter.formatShortFileSize(formatContext, device.uploaded) else "—"
                                            val down = if (device.downloadComplete) Formatter.formatShortFileSize(formatContext, device.downloaded) else "—"
                                            Text(stringResource(R.string.share_active_bytes, device.connectionIds.size, up, down), translate = false,
                                                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        TextButton(enabled = !disconnecting && deviceSnapshot?.complete == true, onClick = {
                                            disconnecting = true
                                            disconnectFailed = false
                                            disconnectJob = scope.launch {
                                                try {
                                                    disconnectFailed = !api.disconnectSharedDevice(device.key, runtime.revision)
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    disconnectFailed = true
                                                } finally {
                                                    disconnecting = false
                                                }
                                            }
                                        }) { Text("断开") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
    if (direct.choosingExit) direct.settings?.let { current ->
        HotspotExitDialog(current, nodes, groups, onDismiss = { direct.choosingExit = false }) { node, group ->
            direct.choosingExit = false
            direct.exit(node, group)
        }
    }
    val reloading = enabled && foreground && runtime.state == ConnectionState.CONNECTING
    if (managingHotspot && foreground && trust.hotspotOnly) {
        ShareGrantDialog(address, nodes, groups, connected = active && address != null, hotspotOnly = true,
            runtimeActive = connected || reloading, onDismiss = { managingHotspot = false })
    }
    grantAddress?.takeIf { reloading || active && it == address }?.let { host ->
        ShareGrantDialog(host, nodes, groups, connected = active && host == address, startCreating = page == 0,
            hotspotOnly = trust.hotspotOnly, runtimeActive = connected || reloading, onDismiss = { grantAddress = null })
    }
}

private const val HOTSPOT_PAGE = -1

private fun hasWifiIdentityPermission(context: android.content.Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Shown next to the proxy schemes: a page for devices without a proxy app. */
internal const val GUIDE = "guide"

internal fun sharePayload(
    address: String, credentials: Pair<String, String>, protocol: String, port: Int = MihomoConfigAssembler.MIXED_PORT,
): String = if (protocol == GUIDE) io.weave.client.core.share.ShareGuide.url(address, credentials.first, credentials.second)
else lanShareUri(address, credentials, protocol, port)

internal fun lanShareUri(
    address: String,
    credentials: Pair<String, String>,
    protocol: String,
    port: Int = MihomoConfigAssembler.MIXED_PORT,
): String {
    require(protocol == "http" || protocol == "socks5")
    return URI(protocol, "${credentials.first}:${credentials.second}", address,
        port, null, null, "Weave Share").toASCIIString()
}
