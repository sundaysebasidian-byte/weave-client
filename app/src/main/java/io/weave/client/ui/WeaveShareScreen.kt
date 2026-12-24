package io.weave.client.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.weave.client.core.diagnostics.SharedDevice
import io.weave.client.core.hotspot.HotspotStage
import io.weave.client.core.vpn.TrustedWifiId
import io.weave.client.data.GrantDisplayName
import io.weave.client.data.LanShareGrant
import io.weave.client.data.ProfileStorage
import io.weave.client.routing.NodeRef
import kotlinx.coroutines.NonCancellable
import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.res.stringResource
import io.weave.client.R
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Everything about sharing on one page: whether it is on, which devices use it, and one button to add
 * another. How a device gets in is only asked when one is added.
 */
@Composable
internal fun WeaveShareScreen(
    enabled: Boolean,
    credentials: Pair<String, String>?,
    onToggle: (Boolean) -> Unit,
    onReveal: () -> Unit,
    onHideCredentials: () -> Unit = {},
    onDismiss: () -> Unit,
    nodes: List<ProxyNode> = emptyList(),
    groups: List<CustomProxyGroup> = emptyList(),
    hotspotPort: HotspotAccessPort? = null,
    liveDevices: (suspend () -> SharedDeviceSnapshot)? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val api = remember(app) { CoreApi(app) }
    val store = remember(app) { LanShareGrantStore(app) }
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val connected = runtime.state == ConnectionState.CONNECTED
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val scope = rememberCoroutineScope()

    val direct = rememberHotspotPageState(hotspotPort)
    LaunchedEffect(foreground, connected) { if (foreground) direct.watch(connected) }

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
    LaunchedEffect(active, trustedLink) {
        addresses = emptyList()
        if (!active) return@LaunchedEffect
        trustedLink?.let { addresses = it.addresses; return@LaunchedEffect }
        while (true) {
            addresses = withContext(Dispatchers.IO) { runCatching { LanProxyAddresses.current(app) }.getOrDefault(emptyList()) }
            delay(4_500)
        }
    }
    val selectable = if (trust.restricted) trustedLink?.addresses.orEmpty() else addresses
    val address = selectedAddress?.takeIf { it in selectable } ?: selectable.firstOrNull()

    var pairing by remember { mutableStateOf<SharePairing?>(null) }
    var pairedGrant by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var scoping by remember { mutableStateOf(false) }
    var fixed by remember { mutableStateOf(false) }
    var openDevice by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    // Grants only change here, so they are read again whenever one of the dialogs closes.
    var epoch by remember { mutableStateOf<String?>(null) }
    var grants by remember { mutableStateOf<List<LanShareGrant>>(emptyList()) }
    suspend fun readGrants() {
        try {
            val read = withContext(Dispatchers.IO) { ProfileStorage.access(app) { ProfileStorage.restoreEpoch(app) to store.active() } }
            epoch = read.first
            grants = read.second
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    LaunchedEffect(foreground, pairing) { if (foreground) readGrants() }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(foreground) {
        while (foreground) {
            now = SystemClock.elapsedRealtime()
            delay(15_000)
        }
    }

    val session = remember(active, trustedLink, runtime.revision) { Any() }
    var snapshot by remember(session) { mutableStateOf<SharedDeviceSnapshot?>(null) }
    var readFailed by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session) {
        while (active) {
            snapshot = try {
                (liveDevices?.invoke() ?: api.sharedDeviceSnapshot()).also { readFailed = false }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                readFailed = true
                null
            }
            delay(1_500)
        }
    }
    val hotspotOn = direct.settings?.enabled == true
    val hotspotStatus = direct.status?.takeIf { hotspotOn && connected }
    val devices = shareDevices(grants, snapshot?.devices.orEmpty(), hotspotStatus?.attached().orEmpty(),
        hotspotStatus?.wifi?.blocked.orEmpty(), now)
    val inUse = devices.count { it.inUse }

    val waiting = when {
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
        else -> null
    }
    val status = when {
        inUse > 0 -> stringResource(R.string.sp_using, inUse)
        // The hotspot has its own line and does not need the proxy to be shared.
        !enabled && hotspotOn && connected -> null
        else -> stringResource(waiting ?: R.string.sp_ready)
    }
    val stage = when {
        !enabled && !hotspotOn -> ShareFlowStage.OFF
        inUse > 0 -> ShareFlowStage.SERVING
        enabled && waiting == null || hotspotStatus?.stage == HotspotStage.ON -> ShareFlowStage.READY
        else -> ShareFlowStage.WAITING
    }

    LaunchedEffect(foreground, address) { onHideCredentials() }

    WeaveToolScreen(
        title = "Weave Share", onDismiss = onDismiss, secure = true,
        actions = {
            HeaderActionButton(Icons.Rounded.Tune, stringResource(R.string.sp_scope), { scoping = true }, Modifier.testTag("share-scope"))
        },
    ) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("share-list"),
            contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.sectionGap),
        ) {
            item(key = "state") {
                SettingsGroup {
                    ToggleSetting(
                        Icons.Rounded.WifiTethering, "开启共享", status, checked = enabled || hotspotOn, forceShowSubtitle = true,
                        translateSubtitle = false,
                        onCheckedChange = { on ->
                            // Off always means that nothing is shared any more, by either route.
                            if (on != enabled) onToggle(on)
                            if (!on && hotspotOn) direct.enable(false)
                        },
                    )
                    SettingsRowDivider()
                    ShareFlowStrip(stage, Modifier.padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = 14.dp))
                    direct.settings?.takeIf { it.enabled }?.let { settings ->
                        SettingsRowDivider()
                        LinkSetting(Icons.Rounded.Wifi, stringResource(R.string.hs_tab),
                            hotspotMessage(settings, direct.status, connected).first,
                            translateSubtitle = false, translateTitle = false, onClick = { direct.opened = true })
                    }
                }
            }
            if (failed || readFailed || direct.failed) item(key = "failed") {
                Text("请求失败", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = WeaveUiTokens.sectionLabelHorizontal))
            }
            if (snapshot?.complete == false) item(key = "incomplete") {
                Text(stringResource(R.string.share_observation_incomplete), translate = false, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = WeaveUiTokens.sectionLabelHorizontal))
            }
            if (direct.blockFailed) item(key = "block") {
                Text(stringResource(R.string.hs_block_failed), translate = false, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = WeaveUiTokens.sectionLabelHorizontal))
            }
            item(key = "devices") {
                SettingsGroup(stringResource(R.string.share_devices)) {
                    if (devices.isEmpty()) Text(
                        stringResource(R.string.sp_none), translate = false, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    )
                    devices.forEachIndexed { index, device ->
                        if (index > 0) SettingsRowDivider(inset = WeaveUiTokens.iconTile + 12.dp)
                        ShareDeviceRow(device, now) { openDevice = device.key }
                    }
                }
            }
        }
        Button(
            onClick = { adding = true },
            shape = RoundedCornerShape(WeaveUiTokens.actionRadius),
            modifier = Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal, vertical = 12.dp)
                .heightIn(min = WeaveUiTokens.actionHeight).testTag("share-add"),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(WeaveUiTokens.iconSize))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.sp_add), translate = false, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }

    if (adding) AddDeviceDialog(onDismiss = { adding = false }) { choice ->
        adding = false
        if (choice == null) direct.opened = true
        else {
            if (!enabled) onToggle(true)
            pairing = choice
        }
    }
    pairing?.let { choice ->
        ShareGrantDialog(address, nodes, groups, connected = active && address != null, pairing = choice, existing = pairedGrant,
            hotspotOnly = trust.hotspotOnly, addresses = selectable, onAddress = { selectedAddress = it },
            waiting = waiting?.let { stringResource(it) }, onDismiss = { pairing = null; pairedGrant = null })
    }
    if (direct.opened) WeaveDialog(
        onDismissRequest = { direct.opened = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.hs_tab), translate = false, fontWeight = FontWeight.Bold) },
        text = {
            DialogNoticeHost {
                LazyColumn(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    hotspotSharePage(direct, connected) { settings ->
                        if (settings.node == null && settings.groupId == null) stringResource(R.string.hs_follow)
                        else exitName(settings.node, settings.groupId, nodes, groups)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { direct.opened = false }) { Text("完成") } },
    )
    if (direct.choosingExit) direct.settings?.let { current ->
        HotspotExitDialog(current, nodes, groups, onDismiss = { direct.choosingExit = false }) { node, group ->
            direct.choosingExit = false
            direct.exit(node, group)
        }
    }
    devices.firstOrNull { it.key == openDevice }?.let { device ->
        val runtimeActive = connected || runtime.state == ConnectionState.CONNECTING
        ShareDeviceDialog(
            device, now, nodes, groups,
            canPair = active && address != null && (device as? ShareDevice.Guest)?.grant?.hotspotAddress
                .let { if (trust.hotspotOnly) it == address else it == null },
            canDisconnect = snapshot?.complete == true,
            onPair = { user -> openDevice = null; pairedGrant = user; pairing = SharePairing.ANY },
            onRename = { user, name ->
                val saved = withContext(Dispatchers.IO) { ProfileStorage.withCurrentEpoch(app, checkNotNull(epoch)) { store.rename(user, name) } }
                readGrants()
                saved
            },
            onDisconnect = { live -> live.map { api.disconnectSharedDevice(it.key, runtime.revision) }.all { it } },
            onRevoke = { user ->
                // Finish a committed revocation even if the page is closed.
                withContext(NonCancellable) {
                    failed = false
                    val revoked = revokeGrant(app, api, store, checkNotNull(epoch), user, runtimeActive)
                    // The dialog closes with the removed grant, so the page has to say that the tunnel was stopped.
                    if (!revoked) failed = true
                    readGrants()
                    revoked
                }
            },
            onBlock = { mac, blocked -> direct.block(mac, blocked) },
            onDismiss = { openDevice = null },
        )
    }
    if (scoping) ShareScopeDialog(
        trust = trust, currentWifi = links.singleOrNull()?.id, locationGranted = locationGranted, enabled = enabled, loaded = trustsLoaded,
        onLocation = { permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
        onSelect = { next ->
            scope.launch {
                failed = false
                try {
                    withContext(Dispatchers.IO) {
                        when {
                            next.hotspotOnly -> trustStore.pinHotspot()
                            next.wifi != null -> trustStore.pin(next.wifi)
                            else -> trustStore.clear()
                        }
                    }
                    trust = next
                    if (enabled) WeaveVpnService.reloadAfterSave(app)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                }
            }
        },
        // The fixed credentials do not work in the hotspot-only mode.
        onFixed = if (trust.hotspotOnly) null else ({ scoping = false; fixed = true }),
        onDismiss = { scoping = false },
    )
    if (fixed) FixedCredentialsDialog(address.takeIf { active }, credentials, waiting?.let { stringResource(it) }, selectable,
        onAddress = { selectedAddress = it }, onReveal = onReveal, onDismiss = { fixed = false; onHideCredentials() })
}

@Composable
private fun exitName(node: NodeRef?, groupId: String?, nodes: List<ProxyNode>, groups: List<CustomProxyGroup>): String {
    val copy = rememberAppOwnedCopy()
    val names = remember(node, nodes) { routeNodeNames(nodes, listOfNotNull(node)) }
    return grantExitLabel(groupId, node, names, remember(groups) { groups.associate { it.id to it.name } }, copy)
}

@Composable
private fun ShareDevice.name(): String = when (this) {
    is ShareDevice.Guest -> grant.title
    is ShareDevice.Known -> live.address
    is ShareDevice.Hotspot -> device.name ?: device.mac
    is ShareDevice.Blocked -> mac
}

@Composable
private fun ShareDevice.state(now: Long): String = when (this) {
    is ShareDevice.Guest -> stringResource(if (inUse) R.string.sp_online else R.string.sp_offline) + " · " +
        stringResource(R.string.sp_left, coarseRemaining(grant.expiresAtMs - now))
    is ShareDevice.Known -> stringResource(R.string.sp_online)
    is ShareDevice.Hotspot -> stringResource(R.string.hs_tab)
    is ShareDevice.Blocked -> stringResource(R.string.hs_blocked)
}

/** The page's one kind of row: tinted while the device is in use. */
@Composable
private fun ShareDeviceRow(device: ShareDevice, now: Long, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = 10.dp).testTag("share-device"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tone = if (device.inUse) WeaveStatusTone.PROGRESS else WeaveStatusTone.NEUTRAL
        WeaveIconTile(
            when (device) {
                is ShareDevice.Hotspot -> Icons.Rounded.Wifi
                is ShareDevice.Blocked -> Icons.Rounded.Block
                else -> Icons.Rounded.Devices
            },
            container = weaveToneContainer(tone), tint = weaveToneColor(tone),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(device.name(), translate = false, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(device.state(now), translate = false, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(WeaveUiTokens.iconSize).mirrorInRtl())
    }
}

/** Null means the hotspot, which needs no code of its own. */
@Composable
private fun AddDeviceDialog(onDismiss: () -> Unit, onChoose: (SharePairing?) -> Unit) = WeaveDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.sp_how), translate = false, fontWeight = FontWeight.Bold) },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable fun choice(icon: ImageVector, title: Int, detail: Int, tag: String, enabled: Boolean = true, onClick: () -> Unit) =
                WeaveActionRow(icon, stringResource(title), onClick, Modifier.testTag(tag), supporting = stringResource(detail),
                    enabled = enabled, translateTitle = false, translateSupporting = false)
            choice(Icons.Rounded.Public, R.string.sp_web, R.string.sp_web_for, "share-add-web") { onChoose(SharePairing.WEB) }
            choice(Icons.Rounded.QrCode, R.string.sp_app, R.string.sp_app_for, "share-add-app") { onChoose(SharePairing.APP) }
            choice(Icons.Rounded.Wifi, R.string.sp_hot, if (HotspotShare.supported) R.string.sp_hot_for else R.string.hs_android13,
                "share-add-hotspot", HotspotShare.supported) { onChoose(null) }
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
)

@Composable
private fun ShareScopeDialog(
    trust: TrustedLanPolicy, currentWifi: TrustedWifiId?, locationGranted: Boolean, enabled: Boolean, loaded: Boolean,
    onLocation: () -> Unit, onSelect: (TrustedLanPolicy) -> Unit, onFixed: (() -> Unit)?, onDismiss: () -> Unit,
) = WeaveDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.sp_scope), translate = false, fontWeight = FontWeight.Bold) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Widening the scope under running connections is not offered; narrowing it is.
            val pinnedWifi = trust.restricted && !trust.hotspotOnly
            WeaveChoiceRow(stringResource(R.string.sp_any), loaded && !trust.restricted, { onSelect(TrustedLanPolicy(false)) },
                enabled = loaded && (!enabled || !trust.restricted), translateTitle = false)
            val wifi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            WeaveChoiceRow("仅在此 Wi-Fi 共享", loaded && pinnedWifi,
                { if (!pinnedWifi) { if (!locationGranted) onLocation() else currentWifi?.let { onSelect(TrustedLanPolicy(true, it)) } } },
                supporting = if (!wifi) stringResource(R.string.share_trust_api) else if (pinnedWifi) trust.wifi?.ssid else currentWifi?.ssid,
                enabled = wifi && loaded && (pinnedWifi || !trust.hotspotOnly || !enabled) && (pinnedWifi || !locationGranted || currentWifi != null),
                translateSupporting = false)
            WeaveChoiceRow(stringResource(R.string.share_hotspot_scope), loaded && trust.hotspotOnly,
                { if (!trust.hotspotOnly) onSelect(TrustedLanPolicy(true, hotspotOnly = true)) },
                supporting = if (Build.VERSION.SDK_INT >= 36) null else stringResource(R.string.share_hotspot_requires_android16),
                enabled = loaded && (trust.hotspotOnly || Build.VERSION.SDK_INT >= 36 && !enabled), translateTitle = false, translateSupporting = false)
            if (enabled) Text(stringResource(R.string.sp_locked), translate = false, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp))
            if (onFixed != null) {
                WeaveInsetDivider()
                WeaveActionRow(WeaveIcons.Lock, stringResource(R.string.share_show_pairing), onFixed, Modifier.testTag("share-fixed"), translateTitle = false)
            }
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
)

/** The owner's own user name and password: they do not expire and work on every device at once. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FixedCredentialsDialog(
    address: String?, credentials: Pair<String, String>?, waiting: String?, addresses: List<String>,
    onAddress: (String) -> Unit, onReveal: () -> Unit, onDismiss: () -> Unit,
) {
    val copy = rememberAppOwnedCopy()
    var protocol by rememberSaveable { mutableStateOf("socks5") }
    LaunchedEffect(address) { if (address != null) onReveal() }
    val payload = if (address != null && credentials != null) remember(address, credentials, protocol) { sharePayload(address, credentials, protocol) } else null
    var qr by remember { mutableStateOf<Pair<String, ImageBitmap>?>(null) }
    LaunchedEffect(payload) {
        qr = null
        if (payload != null) qr = payload to withContext(Dispatchers.Default) { QrCodeGenerator.create(payload).asImageBitmap() }
    }
    WeaveDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.share_show_pairing), translate = false, fontWeight = FontWeight.Bold) },
        text = {
            DialogNoticeHost {
                Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (address == null) waiting?.let { WeaveStatusPill(it, WeaveStatusTone.CAUTION, translate = false) }
                    if (payload != null && address != null && credentials != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (addresses.size > 1) addresses.forEach { candidate ->
                                FilterChip(candidate == address, { onAddress(candidate) }, { Text(candidate, translate = false) })
                            }
                            listOf("socks5" to "SOCKS5", "http" to "HTTP", GUIDE to stringResource(R.string.sg_page)).forEach { (scheme, label) ->
                                FilterChip(protocol == scheme, { protocol = scheme }, { Text(label, translate = false) })
                            }
                        }
                        ShareCode(qr?.takeIf { it.first == payload }?.second)
                        if (protocol == GUIDE) ShareCopyRow(stringResource(R.string.sg_page), payload, monospace = true) else {
                            val host = if (':' in address) "[$address]" else address
                            ShareCopyRow(stringResource(R.string.share_address_label), "$host:${MihomoConfigAssembler.MIXED_PORT}", monospace = true)
                            ShareCopyRow(copy("用户名"), credentials.first)
                            ShareCopyRow(copy("密码"), credentials.second, monospace = true)
                        }
                    }
                    Text(stringResource(R.string.share_credentials_warning), translate = false, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

@Composable
private fun ShareDeviceDialog(
    device: ShareDevice, now: Long, nodes: List<ProxyNode>, groups: List<CustomProxyGroup>, canPair: Boolean, canDisconnect: Boolean,
    onPair: (String) -> Unit, onRename: suspend (String, String) -> Boolean, onDisconnect: suspend (List<SharedDevice>) -> Boolean,
    onRevoke: suspend (String) -> Boolean, onBlock: (String, Boolean) -> Unit, onDismiss: () -> Unit,
) {
    val copy = rememberAppOwnedCopy()
    val format = rememberByteFormat()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<String?>(null) }
    fun act(close: Boolean = false, action: suspend () -> Boolean) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                failed = !action()
                if (close && !failed) onDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    val live = when (device) {
        is ShareDevice.Guest -> device.live
        is ShareDevice.Known -> listOf(device.live)
        else -> emptyList()
    }
    val grant = (device as? ShareDevice.Guest)?.grant
    WeaveDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(device.name(), translate = false, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val name = renaming
                if (grant != null && name != null) {
                    OutlinedTextField(name, { if (GrantDisplayName.accepts(it)) renaming = it }, singleLine = true, enabled = !busy,
                        label = { Text(stringResource(R.string.share_grant_label), translate = false) }, modifier = Modifier.fillMaxWidth())
                } else {
                    WeaveStatusPill(device.state(now), if (device.inUse) WeaveStatusTone.PROGRESS else WeaveStatusTone.NEUTRAL, translate = false)
                    if (live.isNotEmpty()) WeaveHopChain(listOf("Weave") + live.flatMap { it.exits }.distinct().take(4).ifEmpty { listOf("—") })
                    Column {
                        val address = when (device) {
                            is ShareDevice.Hotspot -> device.device.address
                            else -> live.joinToString("\n") { it.address }.ifEmpty { null }
                        }
                        if (address != null) ShareFact(stringResource(R.string.share_address_label), address)
                        if (device is ShareDevice.Hotspot && device.device.name != null) ShareFact("MAC", device.device.mac)
                        if (grant != null) {
                            ShareFact(copy("出口"), exitName(grant.node, grant.groupId, nodes, groups))
                            ShareFact(stringResource(R.string.hs_limit), leftToRight(grantRate(grant.maxBytesPerSec / 1024)))
                        }
                        if (live.isNotEmpty()) {
                            val up = if (live.all { it.uploadComplete }) format(live.sumOf { it.uploaded }) else "—"
                            val down = if (live.all { it.downloadComplete }) format(live.sumOf { it.downloaded }) else "—"
                            Text(stringResource(R.string.share_active_bytes, live.sumOf { it.connectionIds.size }, up, down), translate = false,
                                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                    if (failed) Text("请求失败", color = MaterialTheme.colorScheme.error)
                    Column {
                        @Composable fun action(icon: ImageVector, title: String, enabled: Boolean = true, onClick: () -> Unit) =
                            WeaveActionRow(icon, title, onClick, enabled = enabled && !busy, translateTitle = false)
                        if (grant != null) {
                            action(Icons.Rounded.QrCode, copy("二维码"), canPair) { onPair(grant.user) }
                            action(Icons.Rounded.Edit, stringResource(R.string.share_grant_rename)) { renaming = grant.label }
                        }
                        if (live.isNotEmpty()) action(Icons.Rounded.LinkOff, copy("断开"), canDisconnect) { act { onDisconnect(live) } }
                        if (grant != null) action(Icons.Rounded.Block, stringResource(R.string.share_revoke)) { act(close = true) { onRevoke(grant.user) } }
                        if (device is ShareDevice.Hotspot) action(Icons.Rounded.Block, stringResource(R.string.hs_block)) { onBlock(device.device.mac, true); onDismiss() }
                        if (device is ShareDevice.Blocked) action(Icons.Rounded.RestartAlt, stringResource(R.string.hs_unblock)) { onBlock(device.mac, false); onDismiss() }
                    }
                }
            }
        },
        confirmButton = {
            val name = renaming
            if (grant != null && name != null) TextButton(enabled = !busy, onClick = { act { onRename(grant.user, name).also { if (it) renaming = null } } }) { Text("保存") }
            else TextButton(enabled = !busy, onClick = onDismiss) { Text("完成") }
        },
        dismissButton = if (renaming == null) null else { { TextButton(enabled = !busy, onClick = { renaming = null }) { Text("返回") } } },
    )
}

@Composable
private fun ShareFact(label: String, value: String) = Row(
    Modifier.fillMaxWidth().heightIn(min = 34.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, translate = false, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.width(16.dp))
    Text(value, translate = false, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium, textAlign = TextAlign.End,
        style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers), modifier = Modifier.weight(1f))
}

/** False when the core did not confirm; the tunnel is then stopped rather than left with a live credential. */
private suspend fun revokeGrant(
    app: Context, api: CoreApi, store: LanShareGrantStore, epoch: String, user: String, runtimeActive: Boolean,
): Boolean {
    withContext(Dispatchers.IO) { ProfileStorage.withCurrentEpoch(app, epoch) { store.remove(user) } }
    if (!runtimeActive || runCatching { api.revokeSharedGrant(user) }.getOrDefault(false)) {
        WeaveVpnService.reloadIfRunning(app)
        return true
    }
    try {
        WeaveVpnService.stop(app)
    } catch (_: IllegalStateException) {
        // The page may have gone into the background after committing the removal.
        app.stopService(android.content.Intent(app, WeaveVpnService::class.java))
    }
    return false
}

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
