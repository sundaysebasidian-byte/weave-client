package io.weave.client.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.ProbeHistory
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.FallbackState
import io.weave.client.data.FallbackStore
import io.weave.client.data.fixedRef
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef
import io.weave.client.subscription.NodeDetails
import io.weave.client.subscription.SubscriptionOptions
import io.weave.client.subscription.convert.CoreProtocol
import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.subscription.multiplierLabel
import io.weave.client.subscription.nodeMultiplier
import io.weave.client.transfer.QrCodeGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun NodeDetailPage(
    node: ProxyNode, title: String, owner: AppViewModel?, health: NodeHealthSnapshot?, checked: Boolean,
    onHistory: () -> Unit, onCopy: (() -> Unit)?, onEdit: (() -> Unit)?, close: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var editor by remember(node) { mutableStateOf<SubscriptionSecretStore.OptionsEditor?>(null) }
    var otherFixedExit by remember(node) { mutableStateOf(false) }
    var details by remember(node) { mutableStateOf<NodeDetails?>(null) }
    var history by remember(node) { mutableStateOf<List<ProbeHistory.Daily>>(emptyList()) }
    var loadFailed by remember(node) { mutableStateOf(false) }
    var failed by remember(node) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var rename by rememberSaveable(node.id) { mutableStateOf(false) }
    var sharing by remember(node) { mutableStateOf(false) }
    var alias by rememberToolDraft(node.id, node.alias) { mutableStateOf(node.alias.orEmpty()) }
    LaunchedEffect(node, owner) {
        try {
            if (owner != null) {
                val initial = owner.subscriptionOptions(node.subscriptionId)
                details = owner.nodeDetails(node, initial)
                editor = initial
                otherFixedExit = owner.hasOtherFixedExit(node.groupRef())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    LaunchedEffect(node, checked, health) {
        try {
            history = withContext(Dispatchers.IO) {
                AndroidProbeHistory.archive(context).daily(AndroidProbeHistory.today(), System.currentTimeMillis(),
                    node.subscriptionId, node.id).orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    fun save(next: SubscriptionOptions) {
        val initial = editor ?: return
        if (owner == null || initial.unreadable || busy) return
        busy = true
        scope.launch {
            try {
                owner.saveSubscriptionOptions(node.subscriptionId, initial, next)
                close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    WeavePage(title, { if (!busy) close() }, secure = true, translateTitle = false,
        modifier = Modifier.testTag("node-detail")) {
        if (node.alias != null) Text(node.name, translate = false, style = MaterialTheme.typography.bodySmall)
        val unknown = stringResource(R.string.library_unknown)
        val protocol = CoreProtocol.entries.find { it.type == node.protocol }?.type ?: unknown
        NodeHealthEvidence(protocol, health, checked)
        WeaveMetricGrid(listOfNotNull(
            WeaveMetric(stringResource(R.string.node_transport), details?.transport ?: unknown),
            WeaveMetric("UDP", when (details?.udp) {
                true -> stringResource(R.string.library_enabled)
                false -> stringResource(R.string.library_disabled)
                null -> unknown
            }),
            WeaveMetric(stringResource(R.string.mt_cipher), details?.encryption ?: unknown),
            nodeMultiplier(node.name)?.let { WeaveMetric(stringResource(R.string.node_multiplier), multiplierLabel(it)) },
        ), columns = 2)
        if (loadFailed) Text("无法读取此订阅设置", color = MaterialTheme.colorScheme.error)
        if (history.isNotEmpty()) {
            Text(stringResource(R.string.library_latency), translate = false)
            ProbeSparkline(history, AndroidProbeHistory.today())
            val rate = 100L * history.sumOf { it.successes } / history.sumOf { it.attempts }.coerceAtLeast(1)
            Text(stringResource(R.string.node_success) + " · $rate%", translate = false)
            ProbeSparkline(history, AndroidProbeHistory.today(), success = true)
        }
        if (failed) Text("保存失败，请重新打开", color = MaterialTheme.colorScheme.error)
        val initial = editor
        val historyRow = @Composable {
            WeaveActionRow(Icons.Rounded.History, stringResource(R.string.node_history), onHistory,
                Modifier.testTag("probe-history-${node.id}"), translateTitle = false)
        }
        if (owner == null || initial == null) WeaveToolSection(contentPadding = PaddingValues(6.dp)) { historyRow() }
        else {
            val options = initial.options
            val dashboard = owner.dashboard.collectAsStateWithLifecycle()
            val routes by owner.routes.collectAsStateWithLifecycle()
            val groups by owner.customGroups.collectAsStateWithLifecycle()
            val ref = node.groupRef()
            val primary by remember(dashboard, ref) { derivedStateOf { dashboard.value.defaultRouteTarget.fixedRef() == ref } }
            val fixed = primary || otherFixedExit || routes.any { it.target.fixedRef() == ref } || groups.any {
                ref in it.via || (it.entryFallbacks.isEmpty() && ref == it.entry) ||
                    (it.strategy == CustomGroupStrategy.SELECT && ref in it.members)
            }
            val editable = !initial.unreadable && !busy
            if (initial.unreadable) Text("无法读取此订阅设置", color = MaterialTheme.colorScheme.error)
            WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
                historyRow()
                WeaveActionRow(Icons.Rounded.DriveFileRenameOutline, stringResource(R.string.node_alias),
                    { rename = true }, Modifier.testTag("node-rename"), enabled = editable, translateTitle = false)
                val hidden = node.individuallyHidden
                WeaveActionRow(if (hidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                    stringResource(if (hidden) R.string.node_unhide else R.string.node_hide), {
                        save(options.copy(hiddenIds = if (hidden) options.hiddenIds - node.id else options.hiddenIds + node.id))
                    }, Modifier.testTag("node-hide"),
                    supporting = when {
                        fixed -> stringResource(R.string.node_fixed)
                        options.hides(node.name) -> stringResource(R.string.node_keyword)
                        else -> null
                    }, enabled = editable && (hidden || !options.hides(node.name)), translateTitle = false, translateSupporting = false)
                WeaveActionRow(Icons.Rounded.QrCode, stringResource(R.string.node_share), { sharing = true },
                    Modifier.testTag("node-share"), translateTitle = false)
                if (onCopy != null) WeaveActionRow(Icons.Rounded.ContentCopy, stringResource(R.string.node_copy_here),
                    onCopy, Modifier.testTag("copy-node-${node.id}"), translateTitle = false)
                if (onEdit != null) WeaveActionRow(Icons.Rounded.Tune, "编辑连接参数", onEdit)
            }
            if (primary) BackupNodePicker(owner, ref)
            if (sharing) NodeShareSheet({ owner.nodeLink(node, initial) }) { sharing = false }
            if (rename) WeaveFormSheet(
                onDismissRequest = { rename = false }, locked = busy,
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                title = { Text(stringResource(R.string.node_alias), translate = false) },
                text = {
                    PrivateInput {
                        OutlinedTextField(alias, { if (it.length <= 80 && it.none(Char::isISOControl)) alias = it },
                            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("node-alias"),
                            placeholder = { Text(node.name, translate = false) })
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        rename = false
                        save(options.copy(aliases = options.aliases + (node.id to alias.trim())))
                    }, enabled = alias.isNotBlank() && alias.trim() != node.alias && editable) { Text("保存") }
                },
                dismissButton = {
                    if (node.alias != null) TextButton(onClick = {
                        rename = false
                        save(options.copy(aliases = options.aliases - node.id))
                    }) { Text(stringResource(R.string.node_original), translate = false) }
                    else TextButton(onClick = { rename = false }) { Text("取消") }
                },
            )
        }
    }
}

@Composable
internal fun NodeShareSheet(load: suspend () -> String?, close: () -> Unit) {
    var confirmed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val title = stringResource(R.string.node_share)
    if (!confirmed) {
        WeaveDialog(onDismissRequest = close, title = { Text(title, translate = false) },
            text = { Text(stringResource(R.string.node_warning), translate = false) },
            confirmButton = { Button({ confirmed = true }, Modifier.testTag("node-reveal")) { Text(stringResource(R.string.node_reveal), translate = false) } },
            dismissButton = { TextButton(close) { Text("取消") } })
        return
    }
    var link by remember { mutableStateOf<String?>(null) }
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    var done by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        try {
            val value = load()
            link = value
            if (value != null) image = withContext(Dispatchers.Default) {
                try { QrCodeGenerator.create(value).asImageBitmap() } catch (_: com.google.zxing.WriterException) { null }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally { done = true }
    }
    WeaveSheet(close, title = title, translateTitle = false, secure = true) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp)) {
            val value = link
            when {
                !done -> WeaveBusy()
                failed -> Text("无法读取此订阅设置")
                value == null -> Text(stringResource(R.string.node_lossy), translate = false)
                else -> {
                    image?.let {
                        Image(it, localizedContentDescription("二维码"), Modifier.align(Alignment.CenterHorizontally).size(240.dp).clip(RoundedCornerShape(WeaveUiTokens.radiusSmall)))
                    } ?: Text(stringResource(R.string.node_qr_long), translate = false)
                    Text(value, translate = false, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 12.dp).testTag("node-link"))
                    Button({ copied = copySensitiveText(context, title, value) }, Modifier.fillMaxWidth()) { Text("复制链接") }
                    if (copied == true) Text(stringResource(R.string.share_copied), translate = false)
                    if (copied == false) Text(stringResource(R.string.node_copy_error), translate = false)
                }
            }
        }
    }
}

@Composable
private fun BackupNodePicker(owner: AppViewModel, primary: NodeRef) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { FallbackStore(context) }
    val nodes by owner.nodes.collectAsStateWithLifecycle()
    val providers by owner.subscriptions.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var state by remember(primary) { mutableStateOf<FallbackState?>(null) }
    var picking by rememberSaveable(primary) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(primary) {
        try {
            state = withContext(Dispatchers.IO) { store.read() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
    }
    val current = state
    if (error) Text("保存失败，请重新打开", color = MaterialTheme.colorScheme.error)
    if (current == null) return
    val plan = current.plan?.takeIf { it.primary == primary }
    val spare = plan?.spare
    val choices = remember(nodes, spare, current.last) {
        val refs = listOfNotNull(spare, current.last?.primary, current.last?.spare)
        val resolve = { check: () -> Unit ->
            buildMap {
                for ((index, node) in nodes.withIndex()) {
                    if (index % 128 == 0) check()
                    val ref = refs.find { it.subscriptionId == node.subscriptionId && it.nodeId == node.id }
                    if (ref != null) put(ref, node)
                }
            }
        }
        resolve
    }
    val labels = rememberNodeProjection(nodes.size, choices, choices).orEmpty()
    val chosen = labels[spare]?.takeUnless { it.hidden }
    fun save(next: NodeRef?, automatic: Boolean = false) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                state = withContext(Dispatchers.IO) {
                    store.configure(current, primary, next, automatic).also { WeaveVpnService.fallbackChanged(context) }
                }
                error = false
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
        WeaveActionRow(Icons.Rounded.SwapHoriz, stringResource(R.string.node_spare), { picking = true },
            Modifier.testTag("node-spare"), supporting = chosen?.displayName ?: if (spare != null) INVALID_EXIT_LABEL else null,
            enabled = !busy, translateTitle = false, translateSupporting = chosen == null)
        if (plan != null) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(plan.automatic, !busy && chosen != null,
                role = Role.Switch, onValueChange = { save(spare, it) }).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.node_automatic), Modifier.weight(1f), translate = false)
                Switch(plan.automatic, null, enabled = !busy && chosen != null)
            }
            TextButton({ save(null) }, enabled = !busy) { Text("清除") }
        }
        current.last?.let { last ->
            val previous = labels[last.primary]
            val next = labels[last.spare]
            val whenChanged = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(current.time))
            Text(stringResource(if (last.automatic) R.string.node_auto_record else R.string.node_manual_record) +
                " · $whenChanged\n${previous?.displayName ?: "—"} → ${next?.displayName ?: "—"}",
                Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                translate = false, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (picking) {
        val project = remember(nodes, providers, primary) {
            { check: () -> Unit ->
                val allowed = providers.filter { it.enabled && it.hasRuntimePayload }.mapTo(hashSetOf()) { it.id }
                nodes.filterIndexed { i, it ->
                    if (i % 128 == 0) check()
                    it.subscriptionId in allowed && !it.hidden &&
                        (it.subscriptionId != primary.subscriptionId || it.id != primary.nodeId)
                }
            }
        }
        val candidates = rememberNodeProjection(nodes.size, project, project) ?: return
        NodePickerDialog(candidates, setOfNotNull(chosen?.measureLine()), 1, { picking = false }) { lines ->
            picking = false
            val selected = candidates.singleOrNull { it.measureLine() == lines.single() }
            if (selected != null) save(selected.groupRef()) else error = true
        }
    }
}
