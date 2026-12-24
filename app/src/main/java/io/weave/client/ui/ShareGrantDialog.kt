package io.weave.client.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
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
    pairing: SharePairing = SharePairing.ANY,
    /** Shows this saved grant again instead of making a new one. */
    existing: String? = null,
    hotspotOnly: Boolean = false,
    addresses: List<String> = listOfNotNull(address),
    onAddress: (String) -> Unit = {},
    /** Why no code can be made yet, while [connected] is false. */
    waiting: String? = null,
    onDismiss: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { LanShareGrantStore(app) }
    val scope = rememberCoroutineScope()
    val copy = rememberAppOwnedCopy()
    var epoch by remember { mutableStateOf<String?>(null) }
    var grants by remember { mutableStateOf<List<LanShareGrant>>(emptyList()) }
    var selected by remember { mutableStateOf(existing) }
    var edits by remember { mutableStateOf(existing == null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val lifecycleChangedAt = remember(resumed) { SystemClock.elapsedRealtime() }
    var tick by remember { mutableStateOf(lifecycleChangedAt) }
    val now = maxOf(tick, lifecycleChangedAt)
    var label by remember { mutableStateOf("") }
    var custom by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf(DEFAULT_GRANT_MINUTES.toString()) }
    var rate by remember { mutableStateOf(MAX_GRANT_KIB.toString()) }
    val limits = grantDraftLimits(minutes, rate)
    var protocol by remember { mutableStateOf(if (pairing == SharePairing.APP) "socks5" else GUIDE) }
    var node by remember { mutableStateOf<NodeRef?>(null) }
    var groupId by remember { mutableStateOf<String?>(null) }
    val exitPools = remember(groups) { groups.filter { it.strategy == CustomGroupStrategy.FAILOVER } }
    val groupNames = remember(groups) { groups.associate { it.id to it.name } }
    var query by remember { mutableStateOf("") }
    val term = query.trim()
    var advanced by remember { mutableStateOf(false) }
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
        title = {
            Text(stringResource(when (pairing) {
                SharePairing.WEB -> R.string.sp_web
                SharePairing.APP -> R.string.sp_app
                SharePairing.ANY -> R.string.share_pair_device
            }), translate = false, fontWeight = FontWeight.Bold)
        },
        text = {
            DialogNoticeHost {
                LazyColumn(Modifier.heightIn(max = 490.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (failed) item { Text("请求失败", color = MaterialTheme.colorScheme.error) }
                    if (addresses.size > 1) item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            addresses.forEach { candidate ->
                                FilterChip(candidate == address, { onAddress(candidate) }, { Text(candidate, translate = false) })
                            }
                        }
                    }
                    if (edits) {
                        if (!connected && waiting != null) item {
                            WeaveStatusPill(waiting, WeaveStatusTone.CAUTION, translate = false)
                        }
                        item {
                            OutlinedTextField(label, { if (GrantDisplayName.accepts(it)) label = it },
                                label = { Text(stringResource(R.string.share_grant_label), translate = false) },
                                singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                        }
                        if (!advanced) item {
                            WeaveActionRow(
                                Icons.Rounded.Tune, stringResource(R.string.share_tune_limits), { advanced = true }, Modifier.testTag("share-options"),
                                supporting = listOfNotNull(
                                    minutes.toIntOrNull()?.let { leftToRight(grantDuration(it)) }, rate.toIntOrNull()?.let { leftToRight(grantRate(it)) },
                                    grantExitLabel(groupId, node, null, groupNames, copy),
                                ).joinToString(" · "),
                                translateSupporting = false, translateTitle = false,
                            )
                        }
                        if (advanced) item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!custom) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    (listOf(15, 60, 8 * 60, 24 * 60, MAX_GRANT_MINUTES) + listOfNotNull(minutes.toIntOrNull())).distinct().sorted().forEach { duration ->
                                        FilterChip(minutes == duration.toString(), { minutes = duration.toString() }, { Text(leftToRight(grantDuration(duration)), translate = false) })
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (!custom) {
                                        (listOf(256, 1024, 5 * 1024, MAX_GRANT_KIB) + listOfNotNull(rate.toIntOrNull())).distinct().sorted().forEach { speed ->
                                            FilterChip(rate == speed.toString(), { rate = speed.toString() }, { Text(leftToRight(grantRate(speed)), translate = false) })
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
                                        label = { Text("1–$MAX_GRANT_KIB KiB/s", translate = false) }, singleLine = true, enabled = !busy,
                                        isError = rate.toIntOrNull() !in 1..MAX_GRANT_KIB,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1.4f))
                                }
                                if ((minutes.toIntOrNull() ?: 0) > 60) Text(stringResource(R.string.share_until_restart), translate = false,
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedTextField(query, { query = boundedSearchInput(it, 100) }, label = { Text("搜索节点") }, modifier = Modifier.fillMaxWidth())
                                WeaveChoiceRow("自动选择", node == null && groupId == null, { node = null; groupId = null }, enabled = !busy)
                            }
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
                        if ((minutes.toIntOrNull() ?: 0) > 60 && !advanced) item {
                            Text(stringResource(R.string.share_until_restart), translate = false, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        if (savedSelection != null && visible == null) item {
                            Text(stringResource(if (requested != null && checking) R.string.share_grant_checking else R.string.share_grant_not_applied), translate = false)
                            if (!checking && canPair) TextButton(onClick = {
                                attempt++
                                change { WeaveVpnService.reload(app) }
                            }, enabled = !busy) { Text(stringResource(R.string.share_grant_retry), translate = false) }
                        }
                        if (visible != null) item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (pairing != SharePairing.WEB) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val schemes = listOf("socks5" to "SOCKS5", "http" to "HTTP") +
                                        if (pairing == SharePairing.ANY) listOf(GUIDE to stringResource(R.string.sg_page)) else emptyList()
                                    schemes.forEach { (scheme, caption) ->
                                        FilterChip(protocol == scheme, { protocol = scheme }, { Text(caption, translate = false) })
                                    }
                                }
                                ShareCode(qr?.takeIf { it.first == qrPayload }?.second)
                                Text(stringResource(
                                    if (protocol == GUIDE) R.string.sg_scan else if (hotspotOnly) R.string.share_scan_on_other else R.string.sp_app_for),
                                    translate = false, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth())
                                // The page names everything itself.
                                if (protocol == GUIDE) ShareCopyRow(stringResource(R.string.sg_page), qrPayload.orEmpty(), monospace = true) else {
                                    val host = address.orEmpty().let { if (':' in it) "[$it]" else it }
                                    ShareCopyRow(stringResource(R.string.share_address_label), "$host:${LanShareGrantStore.PORT}", monospace = true)
                                    ShareCopyRow(copy("用户名"), visible.user)
                                    ShareCopyRow(copy("密码"), visible.password, monospace = true)
                                }
                                Text(stringResource(R.string.share_credentials_warning), translate = false, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (edits) TextButton(enabled = epoch != null && canPair && !busy && limits != null && hasRoom, onClick = {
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
            }) { Text(stringResource(R.string.share_make_code), translate = false) }
            else TextButton(enabled = !busy, onClick = onDismiss) { Text("完成") }
        },
        dismissButton = if (!edits) null else {
            { TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") } }
        },
    )
}

/** A code large enough to scan across a table; the empty plate keeps the dialog from jumping. */
@Composable
internal fun ShareCode(code: ImageBitmap?) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(WeaveUiTokens.actionRadius), color = Color.White) {
            Box(Modifier.padding(10.dp).size(208.dp), contentAlignment = Alignment.Center) {
                code?.let { Image(it, localizedContentDescription("二维码"), Modifier.fillMaxSize()) }
            }
        }
    }
}

/** What the other device can do with a grant. */
internal enum class SharePairing { WEB, APP, ANY }
