package io.weave.client.ui

import android.os.SystemClock
import android.text.format.Formatter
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.data.GrantDisplayName
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.share.confirmLocalGrant
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.LanShareGrant
import io.weave.client.data.LanShareGrantStore
import io.weave.client.data.ProfileStorage
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.transfer.QrCodeGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShareGrantDialog(
    address: String?,
    nodes: List<ProxyNode>,
    groups: List<CustomProxyGroup>,
    connected: Boolean,
    startCreating: Boolean = false,
    hotspotOnly: Boolean = false,
    runtimeActive: Boolean = connected,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = androidx.compose.ui.platform.LocalResources.current.configuration
    // Byte units follow the app language, not the process default locale.
    val formatContext = remember(context, configuration) { context.createConfigurationContext(configuration) }
    val app = context.applicationContext
    val store = remember(app) { LanShareGrantStore(app) }
    val api = remember(app) { CoreApi(app) }
    val scope = rememberCoroutineScope()
    val copy = rememberAppOwnedCopy()
    var epoch by remember { mutableStateOf<String?>(null) }
    var grants by remember { mutableStateOf<List<LanShareGrant>>(emptyList()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var edits by remember { mutableStateOf(startCreating) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val lifecycleChangedAt = remember(resumed) { SystemClock.elapsedRealtime() }
    var tick by remember { mutableStateOf(lifecycleChangedAt) }
    val now = maxOf(tick, lifecycleChangedAt)
    var label by remember { mutableStateOf("") }
    var renameUser by remember { mutableStateOf<String?>(null) }
    var custom by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf("15") }
    var rate by remember { mutableStateOf("256") }
    val limits = grantDraftLimits(minutes, rate)
    var protocol by remember { mutableStateOf("socks5") }
    var node by remember { mutableStateOf<NodeRef?>(null) }
    var groupId by remember { mutableStateOf<String?>(null) }
    val exitPools = remember(groups) { groups.filter { it.strategy == CustomGroupStrategy.FAILOVER } }
    val groupNames = remember(groups) { groups.associate { it.id to it.name } }
    var query by remember { mutableStateOf("") }
    val pinned = remember(grants) { grants.mapNotNull { it.node }.distinct() }
    val names = if (!edits && pinned.isNotEmpty()) {
        val nameScope = remember(nodes, pinned) { Any() }
        val buildNames = remember(nameScope) {
            { check: () -> Unit -> routeNodeNames(nodes, pinned, check) }
        }
        rememberNodeProjection(nodes.size, nameScope, buildNames)
    } else emptyMap()
    val term = query.trim()
    var advanced by remember { mutableStateOf(!hotspotOnly) }
    val matching = if (edits && advanced) rememberNodeChoices(nodes, term) else emptyList()

    LaunchedEffect(store) {
        try {
            val (currentEpoch, currentGrants) = withContext(Dispatchers.IO) {
                ProfileStorage.access(app) { ProfileStorage.restoreEpoch(app) to store.active() }
            }
            epoch = currentEpoch
            grants = currentGrants
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    LaunchedEffect(resumed) { if (!resumed) selected = null }
    val lastExpiry = remember(grants) { grants.maxOfOrNull { it.expiresAtMs } }
    LaunchedEffect(lastExpiry, resumed) {
        if (resumed) tickGrantCountdown(lastExpiry, SystemClock::elapsedRealtime, { tick = it }, { delay(it) })
    }
    val hasRoom = grants.count { it.expiresAtMs > now } < LanShareGrantStore.MAX_GRANTS
    val active = grants.filter { it.expiresAtMs > now && (it.hotspotAddress != null) == hotspotOnly }
    val savedSelection = active.firstOrNull { it.user == selected }
    val canPair = connected && address != null && resumed
    val requested = if (canPair) savedSelection?.takeIf { !hotspotOnly || it.hotspotAddress == address } else null
    // A connected VPN may still be running the previous config. Never generate or render
    // credentials merely because a reload was queued, even when reopening an existing grant.
    val runtime by VpnRuntimeState.snapshot.collectAsState()
    var attempt by remember { mutableStateOf(0) }
    val receipt = remember(address, requested?.user, requested?.password) {
        if (address != null && requested != null) io.weave.client.core.share.ConfiguredGrant.receipt(address, requested.user, requested.password) else null
    }
    val configured = receipt != null && receipt in runtime.configuredGrantReceipts
    var confirmed by remember(receipt, configured, runtime.revision, attempt) { mutableStateOf(false) }
    var checking by remember(receipt, configured, runtime.revision, attempt) { mutableStateOf(true) }
    LaunchedEffect(receipt, configured, runtime.revision, attempt) {
        val grant = requested ?: return@LaunchedEffect
        val host = address ?: return@LaunchedEffect
        if (!configured) {
            delay(1_800)
            checking = false
            return@LaunchedEffect
        }
        if (!hotspotOnly) {
            // Standard Wi-Fi QR describes the applied configuration, not a successful connection.
            // This remains usable on Android 8/9, which lack VPN socket owner attribution.
            checking = false
            return@LaunchedEffect
        }
        repeat(3) { index ->
            if (index > 0) delay(450L * index)
            if (confirmLocalGrant(app, host, grant)) {
                confirmed = true
                checking = false
                return@LaunchedEffect
            }
        }
        checking = false
    }
    val visible = requested?.takeIf { configured && (!hotspotOnly || confirmed) && it.expiresAtMs > SystemClock.elapsedRealtime() }
    var qr by remember { mutableStateOf<Pair<String, ImageBitmap>?>(null) }
    val qrPayload = visible?.let { sharePayload(checkNotNull(address), it.user to it.password, protocol, LanShareGrantStore.PORT) }
    LaunchedEffect(qrPayload) {
        qr = null
        if (qrPayload != null) qr = qrPayload to withContext(Dispatchers.Default) {
            QrCodeGenerator.create(qrPayload).asImageBitmap()
        }
    }
    fun change(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                action()
                grants = withContext(Dispatchers.IO) { store.active() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    WeaveDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("临时授权", fontWeight = FontWeight.Bold) },
        text = {
            DialogNoticeHost {
                LazyColumn(Modifier.heightIn(max = 490.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (failed) item { Text("请求失败", color = MaterialTheme.colorScheme.error) }
                    if (renameUser != null || edits) item {
                        OutlinedTextField(label, { if (GrantDisplayName.accepts(it)) label = it },
                            label = { Text(stringResource(R.string.share_grant_label), translate = false) },
                            singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    }
                    if (renameUser != null) {
                        item { Text("#" + renameUser.orEmpty().substringAfter('-').take(8), translate = false) }
                    } else if (edits) {
                        if (hotspotOnly) item {
                            Text(stringResource(R.string.share_quick_limits, grantDuration(minutes.toIntOrNull() ?: 0), rate), translate = false)
                            TextButton(onClick = { advanced = !advanced }) { Text(stringResource(R.string.share_tune_limits), translate = false) }
                        }
                        if (advanced) item {
                            Text("TCP · ${LanShareGrantStore.PORT}", translate = false)
                            if (!custom) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                (listOf(15, 60, 8 * 60, 24 * 60, MAX_GRANT_MINUTES) + listOfNotNull(minutes.toIntOrNull())).distinct().sorted().forEach { duration ->
                                    FilterChip(minutes == duration.toString(), { minutes = duration.toString() }, { Text(grantDuration(duration), translate = false) })
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (!custom) {
                                    (listOf(64, 256, 1024) + listOfNotNull(rate.toIntOrNull())).distinct().sorted().forEach { speed ->
                                        FilterChip(rate == speed.toString(), { rate = speed.toString() }, { Text("$speed KiB/s", translate = false) })
                                    }
                                }
                                FilterChip(custom, {
                                    if (custom) { minutes = minutes.toInt().toString(); rate = rate.toInt().toString() }
                                    custom = !custom
                                }, { Text("自定义") }, enabled = !busy && (!custom || limits != null))
                            }
                            if (custom) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(minutes, { if (it.length <= 5 && it.all { c -> c in '0'..'9' }) minutes = it },
                                    label = { Text("1–$MAX_GRANT_MINUTES min", translate = false) }, singleLine = true, enabled = !busy,
                                    isError = minutes.toIntOrNull() !in 1..MAX_GRANT_MINUTES,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                                OutlinedTextField(rate, { if (it.length <= 5 && it.all { c -> c in '0'..'9' }) rate = it },
                                    label = { Text("1–20480 KiB/s", translate = false) }, singleLine = true, enabled = !busy,
                                    isError = rate.toIntOrNull() !in 1..20480,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1.4f))
                            }
                            if ((minutes.toIntOrNull() ?: 0) > 60) Text(stringResource(R.string.share_until_restart), translate = false,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(query, { query = boundedSearchInput(it, 100) }, label = { Text("搜索节点") }, modifier = Modifier.fillMaxWidth())
                            WeaveChoiceRow("自动选择", node == null && groupId == null, { node = null; groupId = null }, enabled = !busy)
                        }
                        if (advanced) items(exitPools, key = { "group.${it.id}" }) { pool ->
                            WeaveChoiceRow(pool.name, groupId == pool.id, { groupId = pool.id; node = null },
                                supporting = "故障切换", enabled = !busy, translateTitle = false)
                        }
                        if (advanced && matching == null) item { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                        if (advanced) items(matching.orEmpty(), key = { "${it.subscriptionId}/${it.id}" }) { candidate ->
                            val reference = NodeRef(candidate.subscriptionId, candidate.id)
                            val displayName = remember(candidate.name) { NodeDisplayName.core(candidate.name) }
                            WeaveChoiceRow(displayName, node == reference, { node = reference; groupId = null },
                                enabled = !busy, translateTitle = false)
                        }
                    } else {
                        if (savedSelection != null && visible == null) item {
                            Text(stringResource(if (requested != null && checking) R.string.share_grant_checking else R.string.share_grant_not_applied), translate = false)
                            if (!checking && canPair) TextButton(onClick = {
                                attempt++
                                change { WeaveVpnService.reload(app) }
                            }, enabled = !busy) { Text(stringResource(R.string.share_grant_retry), translate = false) }
                        }
                        if (visible != null) {
                            item {
                                Text(stringResource(
                                    if (protocol == GUIDE) R.string.sg_scan else if (hotspotOnly) R.string.share_scan_on_other else R.string.share_grant_configured), translate = false)
                                val host = address.orEmpty().let { if (':' in it) "[$it]" else it }
                                Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    // The page names everything itself.
                                    if (protocol == GUIDE) ShareCopyRow(stringResource(R.string.sg_page), qrPayload.orEmpty(), monospace = true) else {
                                        ShareCopyRow(stringResource(R.string.share_address_label), "$host:${LanShareGrantStore.PORT}", monospace = true)
                                        ShareCopyRow(copy("用户名"), visible.user)
                                        ShareCopyRow(copy("密码"), visible.password, monospace = true)
                                    }
                                }
                                if (protocol != GUIDE) Text("HTTP / SOCKS5", translate = false, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("http" to "HTTP", "socks5" to "SOCKS5", GUIDE to stringResource(R.string.sg_page)).forEach { (scheme, caption) ->
                                        FilterChip(protocol == scheme, { protocol = scheme }, { Text(caption, translate = false) })
                                    }
                                    TextButton(onClick = { selected = null }) { Text("收起") }
                                }
                                qr?.takeIf { it.first == qrPayload }?.let {
                                    Image(it.second, localizedContentDescription("二维码"), Modifier.size(220.dp).padding(4.dp))
                                }
                            }
                        }
                        item {
                            Button(enabled = canPair && epoch != null && !busy && hasRoom, onClick = { label = ""; selected = null; edits = true }) {
                                Text("临时授权")
                            }
                        }
                        items(active, key = LanShareGrant::user) { grant ->
                            androidx.compose.material3.Surface(shape = WeaveRowShape, color = weaveToneContainer(WeaveStatusTone.NEUTRAL)) {
                                Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    val shortId = "#" + grant.user.substringAfter('-').take(8)
                                    Text(listOf(grant.label, shortId).filter(String::isNotEmpty).joinToString(" · "),
                                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, translate = false)
                                    val exitLabel = remember(grant.groupId, grant.node, names, groupNames, copy) {
                                        grantExitLabel(grant.groupId, grant.node, names, groupNames, copy)
                                    }
                                    Text(exitLabel, translate = false, color = MaterialTheme.colorScheme.primary)
                                    val rateLabel = remember(formatContext, grant.maxBytesPerSec) {
                                        Formatter.formatShortFileSize(formatContext, grant.maxBytesPerSec.toLong()) + "/s"
                                    }
                                    GrantTimerChip(grant.expiresAtMs - now, rateLabel)
                                    FlowRow {
                                        TextButton(onClick = { selected = null; label = grant.label; renameUser = grant.user },
                                            enabled = epoch != null && !busy) { Text(stringResource(R.string.share_grant_rename), translate = false) }
                                        TextButton(onClick = { selected = grant.user }, enabled = canPair && (!hotspotOnly || grant.hotspotAddress == address) && !busy) { Text("二维码") }
                                        TextButton(onClick = {
                                            change {
                                                // Finish a committed revocation even if the dialog is dismissed.
                                                withContext(kotlinx.coroutines.NonCancellable) {
                                                    withContext(Dispatchers.IO) {
                                                        ProfileStorage.withCurrentEpoch(app, checkNotNull(epoch)) { store.remove(grant.user) }
                                                    }
                                                    if (selected == grant.user) selected = null
                                                    if (runtimeActive && !runCatching { api.revokeSharedGrant(grant.user) }.getOrDefault(false)) {
                                                        // Do not leave an unacknowledged credential active pending a reload.
                                                        try {
                                                            WeaveVpnService.stop(app)
                                                        } catch (_: IllegalStateException) {
                                                            // UI may have gone into the background after committing the removal.
                                                            app.stopService(android.content.Intent(app, WeaveVpnService::class.java))
                                                        }
                                                        failed = true
                                                    } else {
                                                        WeaveVpnService.reloadIfRunning(app)
                                                    }
                                                }
                                            }
                                        }, enabled = epoch != null && !busy && resumed) {
                                            Text(if (hotspotOnly) stringResource(R.string.share_revoke) else copy("删除"), translate = false)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val renaming = renameUser
            if (renaming != null) TextButton(enabled = epoch != null && !busy, onClick = {
                val newLabel = label
                change {
                    val saved = withContext(Dispatchers.IO) {
                        ProfileStorage.withCurrentEpoch(app, checkNotNull(epoch)) { store.rename(renaming, newLabel) }
                    }
                    renameUser = null
                    if (!saved) failed = true
                }
            }) { Text("保存") }
            else if (edits) TextButton(enabled = epoch != null && canPair && !busy && limits != null && hasRoom, onClick = {
                val chosenNode = node
                val chosenGroup = groupId
                val chosenLabel = label
                if (limits != null) change {
                    val grant = withContext(Dispatchers.IO) {
                        ProfileStorage.withCurrentEpoch(app, checkNotNull(epoch)) {
                            store.create(chosenNode, limits.durationMs, limits.bytesPerSec, chosenGroup, chosenLabel,
                                hotspotAddress = if (hotspotOnly) checkNotNull(address) else null)
                        }
                    }
                    // Refresh the list before dispatch: a failed dispatch must not hide the newly saved
                    // device or invite a duplicate. Retry reapplies the same saved grant.
                    grants = withContext(Dispatchers.IO) { store.active() }
                    selected = grant.user
                    edits = false
                    WeaveVpnService.reload(app)
                }
            }) { Text(if (hotspotOnly) stringResource(R.string.share_make_code) else copy("保存"), translate = false) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { if (renameUser != null) renameUser = null else if (edits) edits = false else onDismiss() }) {
            Text(if (edits || renameUser != null) "返回" else "完成")
        } },
    )
}
