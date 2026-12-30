package io.weave.client.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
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
import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.transfer.QrCodeGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun NodeDetailPage(
    node: ProxyNode, title: String, owner: AppViewModel?, health: NodeHealthSnapshot?,
    checks: SubscriptionHealthState, canProbe: Boolean, onProbe: () -> Unit,
    onHistory: () -> Unit, onCopy: (() -> Unit)?, onEdit: (() -> Unit)?, close: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var editor by remember(node) { mutableStateOf<SubscriptionSecretStore.OptionsEditor?>(null) }
    var otherFixedExit by remember(node) { mutableStateOf(false) }
    var details by remember(node) { mutableStateOf<NodeDetails?>(null) }
    var history by remember(node) { mutableStateOf<List<ProbeHistory.Daily>>(emptyList()) }
    var historyFailed by remember(node) { mutableStateOf(false) }
    var loadFailed by remember(node) { mutableStateOf(false) }
    var failed by remember(node) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var rename by rememberSaveable(node.id) { mutableStateOf(false) }
    var sharing by rememberSaveable(node.id) { mutableStateOf(false) }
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
    LaunchedEffect(node, checks.checkedAtMillis, health) {
        try {
            history = withContext(Dispatchers.IO) {
                AndroidProbeHistory.archive(context).daily(AndroidProbeHistory.today(), System.currentTimeMillis(),
                    node.subscriptionId, node.id).orEmpty()
            }
            historyFailed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            historyFailed = true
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
    val days = rememberNodeDays(history)
    val reading = nodeReading(health, checks, days)
    val historyLabel = stringResource(R.string.node_history)
    val strokeHeight = pageStrokeHeight()
    val artInk = LocalMonetPainting.current?.ink
    WeaveToolScreen(title, onDismiss = { if (!busy) close() }, secure = true, translateTitle = false,
        // Part of the header, so an art theme's painting reaches down behind the stroke.
        fullWidthSubtitle = {
            UpdateStrand(nodeStroke(reading, health, checks.running), 0, false, artInk,
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).height(strokeHeight))
        }) {
        SpreadColumn(Modifier.weight(1f).testTag("node-detail"), top = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column { NodeHeadline(node, details, health, reading, checks.checkedAtMillis) }
                Spacer(Modifier.height(6.dp))
                NodeProbeButtons(node, checks.running, canProbe, onProbe, onHistory)
                checks.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (historyFailed) Text(stringResource(R.string.probe_history_error), translate = false, color = MaterialTheme.colorScheme.error)
                if (loadFailed || editor?.unreadable == true) Text("无法读取此订阅设置", color = MaterialTheme.colorScheme.error)
                if (failed) Text("保存失败，请重新打开", color = MaterialTheme.colorScheme.error)
                if (days.isNotEmpty()) NodeTrend(days, Modifier.padding(top = 8.dp)
                    .clickable(role = Role.Button, onClickLabel = historyLabel, onClick = onHistory))
            }
        }, bottom = {
            val initial = editor
            if (owner != null && initial != null) {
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
                val hidden = node.individuallyHidden
                val keyword = options.hides(node.name)
                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (primary) BackupNodePicker(owner, ref)
                    WeaveToolSection(contentPadding = PaddingValues(horizontal = 6.dp, vertical = 12.dp)) {
                        NodeActions(node.id, hidden, editable, hidden || !keyword,
                            onRename = { rename = true },
                            onHide = {
                                save(options.copy(hiddenIds = if (hidden) options.hiddenIds - node.id else options.hiddenIds + node.id))
                            },
                            onShare = { sharing = true }, onCopy = onCopy)
                        if (fixed || keyword) Text(stringResource(if (fixed) R.string.node_fixed else R.string.node_keyword),
                            Modifier.padding(horizontal = 10.dp), translate = false, style = MaterialTheme.typography.bodySmall)
                        if (onEdit != null) WeaveActionRow(SettingsCategoryIcons.connection, "编辑连接参数", onEdit)
                    }
                }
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
        })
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
        WeaveActionRow(WeaveIcons.Branches, stringResource(R.string.node_spare), { picking = true },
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
