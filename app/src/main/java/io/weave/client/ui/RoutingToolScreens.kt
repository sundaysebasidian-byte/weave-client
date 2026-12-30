package io.weave.client.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.domain.ConnectionState
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomProxyGroupValidator
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.NodeRef
import io.weave.client.routing.MemberFilter
import io.weave.client.routing.readCustomProxyGroup
import io.weave.client.routing.toJson
import io.weave.client.routing.RemoteRuleSet
import io.weave.client.routing.RuleSetBehavior
import io.weave.client.routing.SignedRuleFeed
import io.weave.client.routing.SignedRuleTrust
import io.weave.client.routing.supportsScheduledVerification
import io.weave.client.routing.signedRuleEvidence
import io.weave.client.transfer.BackupCodec
import io.weave.client.transfer.WeaveBackup
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

// Remote rule sets ------------------------------------------------------------------------------

@Composable
internal fun RuleSetsScreen(
    state: RuleSetState,
    onSave: (RemoteRuleSet, (Boolean) -> Unit) -> Unit,
    onRefreshAll: () -> Unit,
    onAutoRefresh: (String, Boolean) -> Unit,
    onRestore: (String, String?) -> Unit,
    onRotate: (RemoteRuleSet, (Boolean) -> Unit) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var editor by rememberSaveable(stateSaver = Saver<RuleSetEditing?, String>(
        save = { editor -> editor?.let { it.setId.orEmpty() } },
        restore = { RuleSetEditing(it.ifEmpty { null }) },
    )) { mutableStateOf<RuleSetEditing?>(null) }
    val largestSet = remember(state.sets) { state.sets.maxOfOrNull { it.entryCount }?.coerceAtLeast(1) ?: 1 }
    WeaveToolScreen(
        title = "远程规则集",
        onDismiss = onDismiss,
        actions = {
            HeaderActionButton(Icons.Rounded.Refresh, localizedContentDescription("全部刷新"), onRefreshAll,
                enabled = !state.running && state.sets.isNotEmpty())
            HeaderActionButton(Icons.Rounded.Add, localizedContentDescription("添加规则集"), { editor = RuleSetEditing(null) },
                enabled = !state.running, emphasized = true)
        },
    ) {
        if (state.running) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                WeaveBusy(Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("正在下载并校验", fontSize = 13.sp)
            }
        }
        state.error?.let {
            WeaveNotice(
                icon = Icons.Rounded.Warning,
                message = it,
                tone = WeaveStatusTone.CRITICAL,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.listGap),
        ) {
            if (state.sets.isNotEmpty()) {
                item(key = "overview", contentType = "overview") { RuleSetsOverview(state.sets) }
            }
            if (state.sets.isEmpty()) {
                item {
                    EmptyState(
                        title = "还没有规则集",
                        body = null,
                    )
                }
            }
            items(state.sets, key = { it.id }, contentType = { "rule-set" }) { set ->
                val language = LocalWeaveLanguage.current
                val packaged = LocalReleasedAppCopy.current
                val accent = if (set.enabled) ruleActionColor(set.action) else MaterialTheme.colorScheme.outline
                LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.radiusLarge), modifier = Modifier.fillMaxWidth(), onClick = { editor = RuleSetEditing(set.id) }) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                                Spacer(Modifier.width(8.dp))
                                Text(set.name, fontWeight = FontWeight.Medium, translate = false)
                            }
                            Text(
                                listOf(set.behavior.label, set.action.label, "${set.entryCount} 条").joinToString(" · ") {
                                    resolveAppOwnedCopy(it, language, staged = null, released = packaged)
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                translate = packaged == null,
                            )
                            set.signedRuleEvidence()?.let { evidence ->
                                val active = evidence.activeVersion
                                val expiry = evidence.expiresAt
                                Text(
                                    if (active == null) stringResource(R.string.signed_rule_receipt_missing)
                                    else stringResource(R.string.signed_rule_active_version, active),
                                    modifier = Modifier.testTag("signed-rule-active-${set.id}"),
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false,
                                )
                                if (evidence.restoredEarlier) Text(
                                    stringResource(R.string.signed_rule_highest_version, checkNotNull(evidence.highestVersion)),
                                    modifier = Modifier.testTag("signed-rule-highest-${set.id}"),
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false,
                                )
                                if (expiry != null) {
                                    val locale = androidx.compose.ui.platform.LocalResources.current.configuration.locales[0]
                                    val date = remember(expiry, locale) {
                                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(expiry * 1000))
                                    }
                                    Text(stringResource(R.string.signed_rule_expiration, date),
                                        modifier = Modifier.testTag("signed-rule-expiry-${set.id}"),
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                                }
                            }
                            set.sha256?.let {
                                Text("SHA-256 ${it.take(16)}…", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                            }
                            set.updatedAtMillis?.let {
                                Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                            }
                            if (set.entryCount > 0) {
                                WeaveMeterBar(
                                    fraction = set.entryCount.toFloat() / largestSet,
                                    color = accent,
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        WeaveSwitch(checked = set.enabled, onCheckedChange = { onToggle(set.id, it) })
                    }
                }
            }
        }
    }
    val open = editor
    val active = open?.setId?.let { id -> state.sets.firstOrNull { it.id == id } }
    if (open != null && (open.setId == null || active != null)) {
        val submit = { save: ((Boolean) -> Unit) -> Unit ->
            val submitted = open.beginSave()
            editor = submitted
            save { saved -> editor = editor.afterSave(submitted, saved) }
        }
        RuleSetEditorDialog(
            initial = active,
            onRotate = { submit { done -> onRotate(it, done) } },
            onAutoRefresh = active?.let { set -> { enabled -> onAutoRefresh(set.id, enabled) } },
            onRestore = active?.let { set -> { onRestore(set.id, set.revision); editor = null } },
            running = state.running,
            error = state.error?.takeIf { open.saveFailed },
            onDismiss = { editor = null },
            onSave = { submit { done -> onSave(it, done) } },
            onDelete = active?.let { set -> { onDelete(set.id); editor = null } },
        )
    }
}

private fun customGroupStrategyIcon(strategy: CustomGroupStrategy): ImageVector = when (strategy) {
    CustomGroupStrategy.LOWEST_LATENCY -> Icons.Rounded.Speed
    CustomGroupStrategy.FAILOVER -> Icons.Rounded.SwapVert
    CustomGroupStrategy.LOAD_BALANCE -> Icons.Rounded.Shuffle
    CustomGroupStrategy.SELECT -> Icons.Rounded.Tune
}

@Composable
private fun ruleActionColor(action: LocalRuleAction): Color = when (action) {
    LocalRuleAction.DEFAULT -> MaterialTheme.colorScheme.primary
    LocalRuleAction.DIRECT -> weaveToneColor(WeaveStatusTone.POSITIVE)
    LocalRuleAction.REJECT -> weaveToneColor(WeaveStatusTone.CRITICAL)
}

/** Enabled share as a ring, and how the enabled entries split across actions. */
@Composable
private fun RuleSetsOverview(sets: List<RemoteRuleSet>) {
    val enabled = sets.count(RemoteRuleSet::enabled)
    val colors = LocalRuleAction.entries.associateWith { ruleActionColor(it) }
    val shares = remember(sets, colors) {
        ruleSetActionEntries(sets).map { (action, entries) ->
            WeaveShare(action.label, entries, entries.toString(), colors.getValue(action))
        }
    }
    val entries = shares.sumOf { it.value }
    WeaveToolSection(modifier = Modifier.testTag("rule-sets-overview")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WeaveRing(fraction = enabled.toFloat() / sets.size, size = 56.dp) {
                Text(
                    "$enabled/${sets.size}",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    style = MaterialTheme.typography.labelLarge.merge(TabularNumbers),
                    translate = false,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "$entries 条",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 21.sp,
                    lineHeight = 22.sp,
                    style = MaterialTheme.typography.titleMedium.merge(TabularNumbers),
                )
                WeaveShareBar(shares)
            }
        }
    }
}

private const val RULE_SET_EDITOR_MAX_URL_LENGTH = 2_048

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RuleSetEditorDialog(
    initial: RemoteRuleSet?,
    onAutoRefresh: ((Boolean) -> Unit)? = null,
    onRestore: (() -> Unit)? = null,
    onRotate: ((RemoteRuleSet) -> Unit)? = null,
    running: Boolean,
    onDismiss: () -> Unit,
    onSave: (RemoteRuleSet) -> Unit,
    onDelete: (() -> Unit)?,
    error: String? = null,
) {
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var url by rememberToolDraft { mutableStateOf(initial?.url.orEmpty()) }
    val sourceUrl = url.trim()
    val urlTooLong = sourceUrl.length > RULE_SET_EDITOR_MAX_URL_LENGTH
    var behavior by rememberSaveable { mutableStateOf(initial?.behavior ?: RuleSetBehavior.DOMAIN) }
    var action by rememberSaveable { mutableStateOf(initial?.action ?: LocalRuleAction.DEFAULT) }
    val pinned = initial?.signedTrust
    var pin by rememberToolDraft { mutableStateOf(pinned?.publicKey.orEmpty()) }
    val fingerprint = remember(pin) { SignedRuleFeed.fingerprint(pin.trim()) }
    var includePin by rememberSaveable { mutableStateOf(pinned != null) }
    var confirmRestore by remember(initial?.revision) { mutableStateOf(false) }
    var rotating by rememberSaveable(initial?.revision) { mutableStateOf(false) }
    var reviewPin by remember(pin, rotating) { mutableStateOf(false) }
    val copy = rememberAppOwnedCopy()
    WeaveFormSheet(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加规则集" else "编辑规则集", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (running) Text("正在下载并校验", fontSize = 13.sp)
                else error?.let {
                    WeaveNotice(icon = Icons.Rounded.Warning, message = it, tone = WeaveStatusTone.CRITICAL)
                }
                OutlinedTextField(value = name, onValueChange = { name = io.weave.client.routing.clipRuleSetName(it) }, label = { Text("名称") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                PrivateInput {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("HTTPS 地址") },
                        enabled = pinned == null,
                        singleLine = true,
                        isError = urlTooLong,
                        supportingText = if (urlTooLong) ({ Text(stringResource(R.string.rule_set_url_too_long), translate = false) }) else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text("格式", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RuleSetBehavior.entries.forEach { option ->
                        FilterChip(selected = behavior == option, enabled = pinned == null, onClick = { behavior = option }, label = { Text(option.label) })
                    }
                }
                Text("命中后", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LocalRuleAction.entries.forEach { option ->
                        FilterChip(selected = action == option, onClick = { action = option }, label = { Text(option.label) })
                    }
                }
                if (pinned == null) {
                    FilterChip(selected = includePin, onClick = { includePin = !includePin },
                        label = { Text("验证发布者签名") })
                }
                if (includePin) {
                    if (pinned != null && initial != null && onRotate != null) {
                        TextButton(onClick = { rotating = !rotating; pin = if (rotating) "" else pinned.publicKey }, enabled = !running) {
                            Text(if (rotating) "取消换钥" else "更换发布者公钥")
                        }
                    }
                    if (pinned == null || rotating) {
                        if (rotating && pinned != null) {
                            Text("当前公钥指纹", style = MaterialTheme.typography.labelSmall)
                            Text(SignedRuleFeed.fingerprint(pinned.publicKey).orEmpty(), style = MaterialTheme.typography.bodySmall, translate = false)
                        }
                        PrivateInput {
                            OutlinedTextField(
                                value = pin, onValueChange = { pin = it.take(SignedRuleFeed.MAX_PIN + 1) },
                                label = { Text("发布者公钥") }, placeholder = { Text("Base64 SPKI", translate = false) },
                                isError = pin.isNotBlank() && fingerprint == null, singleLine = true,
                                supportingText = { Text("从独立可信渠道核对公钥；不会随备份迁移。") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        Text("已验证发布者", style = MaterialTheme.typography.labelLarge)
                        if (initial?.supportsScheduledVerification == true && onAutoRefresh != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("每天在非计费网络刷新", modifier = Modifier.weight(1f))
                                WeaveSwitch(checked = initial.autoRefresh, enabled = !running, onCheckedChange = onAutoRefresh)
                            }
                        }
                        val prior = initial?.previousVerifiedVersion
                        if (prior != null && onRestore != null) {
                            if (confirmRestore) {
                                Text("恢复后会暂停此集合自动刷新。", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = onRestore, enabled = !running) { Text("确认恢复") }
                                TextButton(onClick = { confirmRestore = false }) { Text("取消") }
                            } else {
                                TextButton(onClick = { confirmRestore = true }, enabled = !running) {
                                    Text("${copy("恢复上个已验证版本")} · v$prior", translate = false)
                                }
                            }
                        }
                    }
                    if (rotating && fingerprint != null) Text("新公钥指纹", style = MaterialTheme.typography.labelSmall)
                    fingerprint?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, translate = false)
                    }
                }
                Text(
                    if (includePin) "已固定的规则集不随备份迁移。"
                    else "支持每行一条的文本列表或 YAML payload；二进制 .mrs 格式不受支持。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !running && (!rotating || pin.trim() != pinned?.publicKey) && name.isNotBlank() && !urlTooLong && sourceUrl.startsWith("https://", ignoreCase = true) &&
                    (!includePin || fingerprint != null),
                onClick = {
                    if (rotating && initial != null && onRotate != null) {
                        if (!reviewPin) reviewPin = true
                        else onRotate(initial.copy(signedTrust = SignedRuleTrust(pin.trim())))
                    } else onSave(
                        (initial ?: RemoteRuleSet(name = name, url = sourceUrl, behavior = behavior, action = action))
                            .copy(name = name, url = sourceUrl, behavior = behavior, action = action,
                                signedTrust = pinned ?: pin.trim().takeIf { includePin }?.let { SignedRuleTrust(it) }),
                    )
                },
            ) { Text(if (!rotating) "下载并保存" else if (reviewPin) "确认指纹并换钥" else "核对新公钥") }
        },
        dismissButton = {
            var confirmDelete by remember { mutableStateOf(false) }
            if (confirmDelete && onDelete != null) {
                WeaveDialog(
                    onDismissRequest = { confirmDelete = false },
                    title = { Text(androidx.compose.ui.res.stringResource(io.weave.client.R.string.settings_delete_confirm_title), translate = false) },
                    text = { Text(androidx.compose.ui.res.stringResource(io.weave.client.R.string.settings_delete_confirm_body, name.ifBlank { initial?.name.orEmpty() }), translate = false) },
                    confirmButton = {
                        TextButton(onClick = { confirmDelete = false; onDelete() }) {
                            Text("删除", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
                )
            }
            Row {
                onDelete?.let { TextButton(onClick = { confirmDelete = true }) { Text("删除", color = MaterialTheme.colorScheme.error) } }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

// Custom groups and chains -----------------------------------------------------------------------

private enum class HopPicker { ENTRY, BACKUP, VIA }

private data class GroupEditorSession(val epoch: String, val initial: CustomProxyGroup?)

// Group snapshots contain labels, filters and opaque node IDs, never node credentials.
private val groupSessionSaver = listSaver<GroupEditorSession?, String>(
    save = { session -> listOfNotNull(session?.epoch, session?.initial?.toJson()?.toString()) },
    restore = { fields ->
        GroupEditorSession(fields.first(), fields.getOrNull(1)?.let { readCustomProxyGroup(org.json.JSONObject(it)) })
    },
)

private fun savedRefs(refs: Collection<NodeRef>) = refs.flatMap { listOf(it.subscriptionId, it.nodeId) }
private fun restoredRefs(fields: List<String>) = fields.chunked(2) { NodeRef(it[0], it[1]) }
// Empty selections must round-trip too, including when the original group was nonempty.
private val groupHopsSaver = Saver<List<NodeRef>, ArrayList<String>>(
    save = { ArrayList(savedRefs(it)) }, restore = ::restoredRefs,
)
internal val groupMembersSaver = Saver<Set<NodeRef>, ArrayList<String>>(
    save = { ArrayList(savedRefs(it)) }, restore = { restoredRefs(it).toSet() },
)

@Composable
internal fun CustomGroupsScreen(
    groups: List<CustomProxyGroup>,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    profileEpoch: String?,
    onSave: suspend (String, CustomProxyGroup, CustomProxyGroup?) -> Result<Unit>,
    onDelete: suspend (String, CustomProxyGroup) -> Result<Unit>,
    onDismiss: () -> Unit,
    runtimeSnapshots: kotlinx.coroutines.flow.StateFlow<io.weave.client.core.vpn.VpnRuntimeSnapshot> = VpnRuntimeState.snapshot,
    runRecommendation: suspend (android.content.Context, List<CustomProxyGroup>) -> ChainRating? = ::recommendCurrentChains,
) {
    val app = LocalContext.current.applicationContext
    val runtime by runtimeSnapshots.collectAsStateWithLifecycle()
    val connected = runtime.state == ConnectionState.CONNECTED
    val resumed = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow
        .collectAsState().value.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    var comparing by remember(runtime.revision, connected, groups, profileEpoch, resumed) { mutableStateOf(false) }
    var recommended by remember(runtime.revision, connected, groups, profileEpoch) { mutableStateOf<ChainRating?>(null) }
    var evaluated by remember(runtime.revision, connected, groups, profileEpoch) { mutableStateOf(false) }
    LaunchedEffect(comparing, runtime.revision, connected, groups, profileEpoch, resumed) {
        if (!resumed || !comparing || !connected) return@LaunchedEffect
        recommended = runRecommendation(app, groups)
        evaluated = true
        comparing = false
    }
    // An open editor retains its draft and opening epoch. Persistence rejects a stale
    // write, while the recommendation above must never outlive the current profile.
    var session by rememberSaveable(stateSaver = groupSessionSaver) { mutableStateOf<GroupEditorSession?>(null) }
    val scope = remember(groups, nodes, subscriptions) { Any() }
    val project = remember(scope) { { check: () -> Unit ->
        val graph = if (groups.none(CustomProxyGroup::advanced)) null else io.weave.client.routing.groupGraph(
            groups, nodes, subscriptions.filter(Subscription::hasRuntimePayload).mapTo(hashSetOf()) { it.id }, check,
        )
        val counts = buildMap {
            for (g in groups) if (g.advanced) { check(); put(g.id, graph?.resolve(g.id)?.leaves?.size) }
        }
        val needed = groups.flatMap { listOfNotNull(it.entry) + it.via }
        counts to routeNodeNames(nodes, needed, check)
    } }
    val overview = rememberNodeProjection(nodes.size, scope, project)
    val hasChainedGroup = remember(groups) { groups.any { it.entry != null } }
    val largestGroup = remember(groups, overview) {
        groups.maxOfOrNull { group ->
            (if (group.advanced) overview?.first?.get(group.id) else group.members.size) ?: 0
        }?.coerceAtLeast(1) ?: 1
    }
    WeaveToolScreen(
        title = "Weave Chain",
        onDismiss = onDismiss,
        actions = {
            HeaderActionButton(
                Icons.Rounded.Add, localizedContentDescription("新建策略组"),
                onClick = { profileEpoch?.let { session = GroupEditorSession(it, null) } },
                enabled = nodes.isNotEmpty() && profileEpoch != null,
                modifier = Modifier.testTag("add-custom-group"), emphasized = true,
            )
        },
    ) {
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.listGap),
        ) {
            if (groups.isEmpty()) {
                item {
                    EmptyState(
                        title = "还没有自定义策略组",
                        body = null, icon = Icons.Rounded.Route,
                    )
                }
            }
            if (hasChainedGroup) item {
                TextButton(
                    enabled = resumed && !comparing && connected,
                    onClick = { comparing = true },
                ) { Text(if (comparing) "检测中…" else "当前网络推荐") }
                val best = recommended
                if (best != null) {
                    val copy = rememberAppOwnedCopy()
                    Text("${copy("当前网络推荐")} · ${best.group.name} · ${best.latencyMs} ms", translate = false)
                } else if (evaluated) {
                    Text("暂无可用链路")
                }
            }
            items(groups, key = { it.id }, contentType = { "group" }) { group ->
                val language = LocalWeaveLanguage.current
                val packaged = LocalReleasedAppCopy.current
                LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.radiusLarge), modifier = Modifier.fillMaxWidth(), onClick = { profileEpoch?.let { session = GroupEditorSession(it, group) } }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                        val chained = group.entry != null
                        WeaveIconTile(
                            icon = if (chained) Icons.Rounded.Route else customGroupStrategyIcon(group.strategy),
                            tint = if (chained) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            container = weaveToneContainer(if (chained) WeaveStatusTone.POSITIVE else WeaveStatusTone.PROGRESS),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(group.name, fontWeight = FontWeight.SemiBold, translate = false)
                            val count = if (group.advanced) overview?.first?.get(group.id) else group.members.size
                            val memberLabel = if (group.advanced && overview == null) "…" else if (count == null) stringResource(R.string.advanced_group_unavailable)
                                else resolveAppOwnedCopy("${count} 个节点", language, staged = null, released = packaged)
                            val strategyLabel = resolveAppOwnedCopy(group.strategy.label, language, staged = null, released = packaged)
                            Text(
                                "$strategyLabel · $memberLabel",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                translate = false,
                            )
                            if (count != null && count > 0) {
                                WeaveMeterBar(
                                    fraction = count.toFloat() / largestGroup,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                )
                            }
                            group.entry?.let { entry ->
                                val hops = (listOf(entry) + group.via).map {
                                    overview?.second?.get(it)?.let(NodeDisplayName::core) ?: if (overview == null) "…" else "?"
                                }
                                WeaveHopChain(
                                    hops = hops,
                                    leadingLabel = "入口",
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    session?.let { editor ->
        CustomGroupEditor(
            initial = editor.initial,
            otherGroups = groups.filter { it.id != editor.initial?.id },
            subscriptions = subscriptions,
            nodes = nodes,
            onDismiss = { session = null },
            onSave = { group -> onSave(editor.epoch, group, editor.initial).onSuccess { session = null } },
            onDelete = editor.initial?.let { group -> suspend { onDelete(editor.epoch, group).onSuccess { session = null } } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomGroupEditor(
    initial: CustomProxyGroup?,
    otherGroups: List<CustomProxyGroup>,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    onDismiss: () -> Unit,
    onSave: suspend (CustomProxyGroup) -> Result<Unit>,
    onDelete: (suspend () -> Result<Unit>)?,
) {
    var mode by rememberSaveable { mutableStateOf(when {
        initial?.memberFilter != null -> GroupMode.FILTER
        !initial?.childGroups.isNullOrEmpty() -> GroupMode.NESTED
        else -> GroupMode.FIXED
    }) }
    var filter by rememberSaveable(stateSaver = listSaver<MemberFilter, String>(
        save = { listOf(it.subscriptionId, it.include, it.exclude, it.protocol) },
        restore = { MemberFilter(it[0], it[1], it[2], it[3]) },
    )) { mutableStateOf(initial?.memberFilter ?: MemberFilter(
        subscriptions.firstOrNull { it.hasRuntimePayload }?.id.orEmpty(),
    )) }
    var children by rememberSaveable { mutableStateOf(initial?.childGroups.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var strategy by rememberSaveable { mutableStateOf(initial?.strategy ?: CustomGroupStrategy.LOWEST_LATENCY) }
    // A Set's default equality ignores reordering, while select groups use the first member.
    var members by rememberSaveable(stateSaver = groupMembersSaver) {
        mutableStateOf(initial?.members?.toSet().orEmpty(), androidx.compose.runtime.referentialEqualityPolicy())
    }
    var entry by rememberSaveable(stateSaver = Saver<NodeRef?, ArrayList<String>>(
        save = { ArrayList(savedRefs(listOfNotNull(it))) }, restore = { restoredRefs(it).singleOrNull() },
    )) { mutableStateOf(initial?.entry) }
    var chained by rememberSaveable { mutableStateOf(initial?.entry != null) }
    var query by rememberSaveable { mutableStateOf("") }
    var pickingHop by rememberSaveable { mutableStateOf<HopPicker?>(null) }
    var via by rememberSaveable(stateSaver = groupHopsSaver) { mutableStateOf(initial?.via.orEmpty()) }
    var fallbackEntries by rememberSaveable(stateSaver = groupHopsSaver) { mutableStateOf(initial?.entryFallbacks.orEmpty()) }
    val forwarding = remember(entry, fallbackEntries, via) { listOfNotNull(entry) + fallbackEntries + via }
    // Include every selected member, not just search matches: an unlisted ref must remain removable.
    // The same scoped labels cover diagnostics whenever the draft still matches the saved chain.
    val labelRefs = remember(forwarding, members) { forwarding + members }
    val resolvedNames = if (labelRefs.isEmpty()) emptyMap() else {
        val labelScope = remember(nodes, labelRefs) { Any() }
        val lookup = remember(labelScope) {
            { check: () -> Unit -> routeNodeNames(nodes, labelRefs, check) }
        }
        rememberNodeProjection(nodes.size, labelScope, lookup)
    }
    val namesByRef = resolvedNames.orEmpty()
    // Pending work is not evidence that a member was removed from its provider.
    val unlistedMembers = remember(members, resolvedNames) {
        if (resolvedNames == null) emptyList() else unlistedCustomGroupMembers(members, resolvedNames.keys)
    }
    var confirmingDelete by remember { mutableStateOf(false) }
    var saveRejection by remember(initial?.id) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun submit(action: suspend () -> Result<Unit>) {
        if (saving) return
        saving = true
        saveRejection = null
        scope.launch {
            try { action().onFailure { saveRejection = it.message ?: "无法保存策略组" } }
            finally { saving = false }
        }
    }
    val subscriptionNames = remember(subscriptions) { subscriptions.associate { it.id to it.name } }
    val term = query.trim()
    val searchScope = remember(nodes, term) { Any() }
    val groupedNodes = if (mode != GroupMode.FIXED) null else {
        val project = remember(searchScope) { { check: () -> Unit -> groupMatchingCustomGroupNodes(nodes, term, check) } }
        rememberNodeProjection(nodes.size, searchScope, project, debounceMillis = if (term.isEmpty()) 0 else 75)
    }
    val usableSource = mode == GroupMode.FILTER && subscriptions.any { it.id == filter.subscriptionId && it.hasRuntimePayload }
    val preview = if (usableSource && filter.valid()) {
        val draft = filter
        val previewScope = remember(nodes, draft) { Any() }
        val project = remember(previewScope) { { check: () -> Unit -> previewGroupFilter(nodes, draft, check) } }
        rememberNodeProjection(nodes.size, previewScope, project, debounceMillis = 75)
    } else null
    val currentCount = when (mode) {
        GroupMode.FIXED -> members.size
        GroupMode.FILTER -> preview?.count ?: 0
        GroupMode.NESTED -> children.size
    }
    WeaveToolScreen(
        title = if (initial == null) "新建策略组" else "编辑策略组",
        subtitle = when {
            mode == GroupMode.NESTED -> stringResource(R.string.advanced_group_groups, currentCount)
            mode == GroupMode.FILTER && (!usableSource || !filter.valid()) -> stringResource(R.string.advanced_group_unavailable)
            mode == GroupMode.FILTER && preview == null -> stringResource(R.string.advanced_group_filtering)
            mode == GroupMode.FILTER && currentCount > CustomProxyGroupValidator.MAX_MEMBERS ->
                stringResource(R.string.advanced_group_overflow, CustomProxyGroupValidator.MAX_MEMBERS)
            else -> "已选 ${currentCount} 个节点"
        },
        onDismiss = { if (!saving) onDismiss() },
        actions = {
            if (onDelete != null) {
                HeaderActionButton(Icons.Rounded.DeleteOutline, localizedContentDescription("删除"),
                    { confirmingDelete = true }, enabled = !saving)
            }
            TextButton(
                enabled = !saving && (strategy != CustomGroupStrategy.SELECT || mode == GroupMode.NESTED || mode == GroupMode.FIXED && !chained) &&
                    name.isNotBlank() && currentCount in 1..CustomProxyGroupValidator.MAX_MEMBERS && (mode != GroupMode.FIXED || !chained || entry != null),
                modifier = Modifier.monetActionPaper().testTag("save-custom-group"),
                onClick = {
                    val draft = (initial ?: CustomProxyGroup(name = name, members = members.toList()))
                        .copy(name = name, strategy = strategy, members = if (mode == GroupMode.FIXED) members.toList() else emptyList(),
                            memberFilter = filter.takeIf { mode == GroupMode.FILTER },
                            childGroups = if (mode == GroupMode.NESTED) children else emptyList(),
                            entry = entry.takeIf { mode == GroupMode.FIXED && chained },
                            via = if (mode == GroupMode.FIXED && chained) via else emptyList(),
                            entryFallbacks = if (mode == GroupMode.FIXED && chained) fallbackEntries else emptyList())
                    submit { onSave(draft) }
                },
            ) { Text("保存") }
        },
    ) {
        if (saving) WeaveBusy(Modifier.testTag("saving-custom-group").padding(12.dp))
        saveRejection?.let {
            WeaveNotice(
                icon = Icons.Rounded.Warning,
                message = it,
                tone = WeaveStatusTone.CRITICAL,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState).testTag("custom-group-draft-list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("名称") },
                    enabled = !saving, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("custom-group-name"))
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CustomGroupStrategy.entries.forEach { option ->
                        val selectable = option != CustomGroupStrategy.SELECT || mode == GroupMode.NESTED || mode == GroupMode.FIXED && !chained
                        FilterChip(selected = strategy == option, enabled = !saving && selectable, onClick = { strategy = option }, label = {
                            if (option == CustomGroupStrategy.SELECT) Text(stringResource(R.string.net_select), translate = false)
                            else Text(option.label)
                        })
                    }
                }
            }
            item {
                if (strategy == CustomGroupStrategy.SELECT) {
                    Text(stringResource(R.string.net_select_info), translate = false, style = MaterialTheme.typography.bodySmall)
                    if (mode == GroupMode.NESTED && children.isNotEmpty()) {
                        ChoiceChips(children, children.first(), { id -> otherGroups.firstOrNull { it.id == id }?.name ?: "—" }) { id ->
                            if (!saving) children = listOf(id) + (children - id)
                        }
                    }
                    val first = members.firstOrNull()?.takeIf { mode == GroupMode.FIXED }
                    if (first != null) ChoiceChips(members.toList(), first, { namesByRef[it]?.toString() ?: "—" }) { ref ->
                        if (!saving) members = linkedSetOf(ref) + members
                    }
                }
                GroupMembershipEditor(!saving, mode, {
                    mode = it
                    if (mode == GroupMode.FILTER && strategy == CustomGroupStrategy.SELECT) {
                        strategy = CustomGroupStrategy.LOWEST_LATENCY
                    }
                }, subscriptions, filter, { filter = it }, otherGroups, children, { id ->
                    children = if (id in children) children - id else children + id
                })
                if (preview != null && preview.examples.isNotEmpty()) {
                    Text(preview.examples.joinToString(" · ") { NodeDisplayName.core(it) }, translate = false,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("group-filter-examples"))
                }
            }
            if (mode == GroupMode.FIXED) {
            item {
                LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.radiusLarge), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Weave Chain", fontWeight = FontWeight.SemiBold, translate = false)
                            }
                            Spacer(Modifier.width(12.dp))
                            WeaveSwitch(checked = chained, enabled = !saving, onCheckedChange = { enabled ->
                                if (enabled) members = members - forwarding.toSet()
                                chained = enabled
                            })
                        }
                        if (chained) {
                            OutlinedButton(enabled = !saving, onClick = { pickingHop = HopPicker.ENTRY }, modifier = Modifier.fillMaxWidth()) {
                                val language = LocalWeaveLanguage.current
                                val packaged = LocalReleasedAppCopy.current
                                Text(
                                    entry?.displayNameOrId(namesByRef)
                                        ?: resolveAppOwnedCopy("选择入口节点", language, staged = null, released = packaged),
                                    translate = false,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (entry != null) {
                                ChainHopRows(via, namesByRef, enabled = !saving, onReorder = { ref, step ->
                                    via = moveChainHop(via, ref, step)
                                }, onRemove = { via = via - it })
                                if (via.size < CustomProxyGroupValidator.MAX_VIA) {
                                    TextButton(enabled = !saving, onClick = { pickingHop = HopPicker.VIA }) { Text("添加中转节点") }
                                }
                                if (fallbackEntries.isNotEmpty()) {
                                    Text("备用入口", fontWeight = FontWeight.SemiBold)
                                    ChainHopRows(fallbackEntries, namesByRef, enabled = !saving, onReorder = { ref, step ->
                                        fallbackEntries = moveChainHop(fallbackEntries, ref, step)
                                    }, onRemove = { fallbackEntries = fallbackEntries - it })
                                }
                                if (fallbackEntries.size < CustomProxyGroupValidator.MAX_ENTRY_FALLBACKS) {
                                    TextButton(enabled = !saving, onClick = { pickingHop = HopPicker.BACKUP }) { Text("添加备用入口") }
                                }
                            }
                        }
                    }
                }
            }
            if (resolvedNames != null && initial?.entry != null && chained && initial.entry == entry &&
                initial.via == via && initial.entryFallbacks == fallbackEntries && initial.matchesDraftExitSelection(strategy, members)
            ) {
                item { ChainDiagnostics(initial, namesByRef) }
            }
            item {
                LibrarySearchField(
                    "搜索节点", "custom-group-node-search", query, { query = boundedSearchInput(it, 100) }, onSearch = {}, horizontalPadding = 0.dp,
                )
            }
            if (unlistedMembers.isNotEmpty()) {
                item(key = "unlisted-members") { TargetSectionLabel(stringResource(R.string.group_editor_unlisted_members)) }
                items(unlistedMembers, key = { "unlisted/${it.subscriptionId}/${it.nodeId}" }) { ref ->
                    Row(
                        Modifier.fillMaxWidth().toggleable(value = true, enabled = !saving, role = Role.Checkbox,
                            onValueChange = { members = members - ref })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = true, onCheckedChange = null, enabled = !saving)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(subscriptionNames[ref.subscriptionId] ?: ref.subscriptionId, translate = false)
                            Text(ref.nodeId, translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                    }
                }
            }
            if (groupedNodes == null) item {
                WeaveBusy(Modifier.size(20.dp))
            }
            groupedNodes?.forEach { (subscriptionId, subscriptionNodes) ->
                item(key = "header.$subscriptionId") { TargetSectionLabel(subscriptionNames[subscriptionId] ?: "") }
                items(subscriptionNodes, key = { "${it.subscriptionId}/${it.id}" }, contentType = { "node" }) { node ->
                    val ref = NodeRef(node.subscriptionId, node.id)
                    val checked = ref in members
                    val available = !saving && (!chained || ref !in forwarding) &&
                        (checked || members.size < CustomProxyGroupValidator.MAX_MEMBERS)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = checked, enabled = available, role = Role.Checkbox) { select ->
                                // Recheck the live draft: two taps may land before the next composition.
                                if (!select) members = members - ref
                                else if (members.size < CustomProxyGroupValidator.MAX_MEMBERS) members = members + ref
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = available)
                        Spacer(Modifier.width(8.dp))
                        Text(node.displayName, translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        Text(node.protocol, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                    }
                }
            }
            }
        }
    }
    if (confirmingDelete && onDelete != null) {
        WeaveDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("删除策略组？", fontWeight = FontWeight.Bold) },
            text = { Text("默认出口或应用分流若在使用它，将改为阻止联网，直到你重新选择出口。") },
            confirmButton = {
                TextButton(onClick = { confirmingDelete = false; submit(onDelete) }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text("取消") } },
        )
    }
    pickingHop?.let { role ->
        var entryQuery by rememberSaveable { mutableStateOf("") }
        val reserved = remember(entry, forwarding, role) {
            if (role == HopPicker.ENTRY) entry?.let { forwarding - it } ?: forwarding else forwarding
        }
        val entryCandidates = rememberNodeChoices(nodes, entryQuery, reserved)
        WeaveFormSheet(
            onDismissRequest = { pickingHop = null },
            title = { Text(when (role) {
                HopPicker.ENTRY -> "选择入口节点"
                HopPicker.VIA -> "添加中转节点"
                HopPicker.BACKUP -> "添加备用入口"
            }, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LibrarySearchField(
                        "搜索节点", "hop-node-search", entryQuery, { entryQuery = boundedSearchInput(it, 100) }, onSearch = {}, horizontalPadding = 0.dp,
                    )
                    val listState = rememberLazyListState()
                    LazyColumn(Modifier.heightIn(max = 360.dp).weaveScrollRefreshRate(listState), state = listState) {
                        if (entryCandidates == null) item { WeaveBusy(Modifier.size(20.dp)) }
                        items(entryCandidates.orEmpty(), key = { "${it.subscriptionId}/${it.id}" }) { node ->
                            val ref = NodeRef(node.subscriptionId, node.id)
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    when (role) {
                                        HopPicker.ENTRY -> entry = ref
                                        HopPicker.VIA -> via = via + ref
                                        HopPicker.BACKUP -> fallbackEntries = fallbackEntries + ref
                                    }
                                    members = members - ref
                                    pickingHop = null
                                }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WeaveChoiceMark(role == HopPicker.ENTRY && entry == ref)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(node.displayName, translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(subscriptionNames[node.subscriptionId].orEmpty(), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { pickingHop = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ChainHopRows(
    hops: List<NodeRef>,
    names: Map<NodeRef, String>,
    enabled: Boolean,
    onReorder: (NodeRef, Int) -> Unit,
    onRemove: (NodeRef) -> Unit,
) {
    val move by rememberUpdatedState(onReorder)
    hops.forEachIndexed { index, ref ->
        key(ref) {
            Row(
                Modifier.fillMaxWidth().pointerInput(ref, enabled) {
                    if (!enabled) return@pointerInput
                    var drag = 0f
                    detectDragGesturesAfterLongPress(
                        onDragStart = { drag = 0f },
                        onDrag = { change, delta ->
                            change.consume()
                            drag += delta.y
                            if (kotlin.math.abs(drag) >= size.height.toFloat()) {
                                move(ref, if (drag > 0) 1 else -1)
                                drag = 0f
                            }
                        },
                    )
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(ref.displayNameOrId(names), modifier = Modifier.weight(1f), translate = false)
                IconButton(onClick = { onReorder(ref, -1) }, enabled = enabled && index > 0) {
                    Icon(Icons.Rounded.KeyboardArrowUp, localizedContentDescription("上移"))
                }
                IconButton(onClick = { onReorder(ref, 1) }, enabled = enabled && index < hops.lastIndex) {
                    Icon(Icons.Rounded.KeyboardArrowDown, localizedContentDescription("下移"))
                }
                IconButton(onClick = { onRemove(ref) }, enabled = enabled) {
                    Icon(Icons.Rounded.DeleteOutline, localizedContentDescription("删除"))
                }
            }
        }
    }
}

internal fun moveChainHop(hops: List<NodeRef>, ref: NodeRef, step: Int): List<NodeRef> {
    val source = hops.indexOf(ref)
    if (source < 0 || step !in setOf(-1, 1)) return hops
    val target = source + step
    if (target !in hops.indices) return hops
    return hops.toMutableList().apply { add(target, removeAt(source)) }
}

// Backup ------------------------------------------------------------------------------------------

private enum class BackupWay(val label: String, val icon: () -> androidx.compose.ui.graphics.vector.ImageVector) {
    EXPORT("导出", { WeaveIcons.Archive }),
    RESTORE("恢复", { WeaveIcons.Update }),
    WEBDAV("WebDAV", { WeaveIcons.CloudDown }),
}

@Composable
internal fun BackupScreen(
    state: BackupState,
    onExport: (Uri, CharArray) -> Unit,
    onRead: (Uri, CharArray) -> Unit,
    onConfirmRestore: () -> Unit,
    onRestoreScope: ((WeaveBackup.Scope) -> Unit)? = null,
    onWebDav: DavExchange? = null,
    onDismiss: () -> Unit,
) {
    var passphrase by rememberToolDraft { mutableStateOf("") }
    var confirmation by rememberToolDraft { mutableStateOf("") }
    var pickerPending by rememberToolDraft { mutableStateOf(false) }
    var pickerError by remember { mutableStateOf(false) }
    var pickerInterrupted by remember { mutableStateOf(false) }
    var way by rememberSaveable { mutableStateOf(BackupWay.EXPORT) }
    val picker = rememberToolDraft { BackupPickerRequest() }
    fun picked(kind: BackupPickerRequest.Kind, uri: Uri?, callback: (Uri, CharArray) -> Unit) {
        val key = picker.consume(kind, uri != null)
        pickerPending = picker.active
        if (uri != null && key != null) {
            passphrase = ""
            confirmation = ""
            callback(uri, key)
        } else if (uri != null && !pickerPending) {
            pickerInterrupted = true
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        picked(BackupPickerRequest.Kind.EXPORT, uri, onExport)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        picked(BackupPickerRequest.Kind.IMPORT, uri, onRead)
    }
    fun launchPicker(kind: BackupPickerRequest.Kind, legacyImport: Boolean = false, launch: () -> Unit) {
        pickerError = false
        pickerInterrupted = false
        try {
            picker.start(kind, passphrase, legacyImport, launch)
        } catch (_: ActivityNotFoundException) {
            pickerError = true
        } catch (_: SecurityException) {
            pickerError = true
        }
        pickerPending = picker.active
    }
    val busy = state.running || pickerPending
    val longEnough = passphrase.length >= BackupCodec.MIN_PASSPHRASE_LENGTH
    WeaveToolScreen(
        title = "备份与恢复",
        subtitle = stringResource(R.string.backup_forgotten), translateSubtitle = false,
        onDismiss = { if (!pickerPending) onDismiss() },
        secure = true,
    ) {
        // Scrollable so the password form, notes and restore preview remain reachable at 2.0 font.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val copy = rememberAppOwnedCopy()
            val status = if (state.error != null) copy("请求失败") else copy(way.label)
            ToolMotifPicture(if (way == BackupWay.RESTORE) ToolMotif.RETURN else ToolMotif.LOOP,
                stringResource(R.string.tool_summary, copy("备份与恢复"), status), state.error == null)
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackupWay.entries.forEach { option ->
                    if (option != BackupWay.WEBDAV || onWebDav != null) WeaveTile(
                        rememberAppOwnedCopy()(option.label), option.icon(), Modifier.weight(1f).fillMaxHeight().testTag("backup-way-${option.name}"),
                        enabled = !busy, selected = way == option,
                    ) { way = option }
                }
            }
            WeaveToolSection(title = "备份密码", icon = WeaveIcons.Lock) {
                    PrivateInput {
                        OutlinedTextField(
                            value = passphrase,
                            enabled = !busy,
                            onValueChange = { passphrase = it },
                            label = { Text("至少 8 个字符") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (passphrase.isNotEmpty() && way != BackupWay.RESTORE) {
                        val strength = passphraseStrength(passphrase, BackupCodec.MIN_PASSPHRASE_LENGTH)
                        WeaveSegmentMeter(
                            filled = strength,
                            max = 4,
                            color = weaveToneColor(
                                when {
                                    strength <= 1 -> WeaveStatusTone.CRITICAL
                                    strength == 2 -> WeaveStatusTone.CAUTION
                                    else -> WeaveStatusTone.POSITIVE
                                },
                            ),
                            modifier = Modifier.padding(horizontal = 4.dp).testTag("backup-passphrase-strength"),
                        )
                    }
                    if (way != BackupWay.RESTORE) PrivateInput {
                        OutlinedTextField(
                            value = confirmation,
                            enabled = !busy,
                            onValueChange = { confirmation = it },
                            label = { Text("再次输入（导出时）") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            trailingIcon = if (longEnough && confirmation == passphrase) {
                                {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = weaveToneColor(WeaveStatusTone.POSITIVE),
                                    )
                                }
                            } else null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (way == BackupWay.EXPORT) {
                        Button(
                            enabled = !busy && longEnough && passphrase == confirmation,
                            onClick = {
                                launchPicker(BackupPickerRequest.Kind.EXPORT) {
                                    exportLauncher.launch("weave-${System.currentTimeMillis() / 1000}.${BackupCodec.FILE_EXTENSION}")
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("导出备份") }
                    } else if (way == BackupWay.RESTORE) {
                        Button(
                            enabled = !busy && longEnough,
                            onClick = {
                                launchPicker(BackupPickerRequest.Kind.IMPORT) { importLauncher.launch(arrayOf("*/*")) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("读取备份") }
                    }
                    if (way == BackupWay.RESTORE && passphrase.length > BackupPickerRequest.LEGACY_PASSWORD_LIMIT) {
                        TextButton(
                            enabled = !busy,
                            modifier = Modifier.testTag("backup-legacy-password-read"),
                            onClick = {
                                launchPicker(BackupPickerRequest.Kind.IMPORT, legacyImport = true) {
                                    importLauncher.launch(arrayOf("*/*"))
                                }
                            },
                        ) { Text(stringResource(R.string.backup_read_legacy_password), translate = false) }
                    }
            }
            if (way == BackupWay.EXPORT) Text("已固定的规则集不随备份迁移。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (way == BackupWay.WEBDAV && onWebDav != null && state.preview == null) {
                DavPanel(passphrase, longEnough && passphrase == confirmation, state.versions, busy, onWebDav)
            }
            if (pickerError) WeaveNotice(
                icon = Icons.Rounded.Warning,
                message = "无法打开系统文件选择器。请安装或启用文件管理应用后重试。",
                tone = WeaveStatusTone.CRITICAL,
            )
            if (pickerInterrupted) WeaveNotice(
                icon = Icons.Rounded.Warning,
                message = stringResource(R.string.backup_picker_interrupted),
                tone = WeaveStatusTone.CRITICAL,
            )
            if (state.running) WeaveBusy(Modifier.size(22.dp))
            state.error?.let {
                WeaveNotice(icon = Icons.Rounded.Warning, message = it, tone = WeaveStatusTone.CRITICAL)
            }
            state.message?.let {
                WeaveNotice(icon = Icons.Rounded.CheckCircle, message = it, tone = WeaveStatusTone.POSITIVE)
            }
            state.preview?.let { preview ->
                val copy = rememberAppOwnedCopy()
                val locale = androidx.compose.ui.platform.LocalResources.current.configuration.locales[0]
                val formattedTime = DateFormat.getDateTimeInstance(DateFormat.DEFAULT, DateFormat.DEFAULT, locale)
                    .format(Date(preview.createdAtMillis))
                LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.radiusLarge), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("备份内容", fontWeight = FontWeight.SemiBold)
                        Text(formattedTime, fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                        WeaveIconFactGrid(
                            facts = listOf(
                                WeaveIconFact(WeaveIcons.Servers, copy("${preview.subscriptions} 个订阅"), preview.subscriptions > 0),
                                WeaveIconFact(WeaveIcons.Apps, copy("${preview.routes} 条应用分流"), preview.routes > 0),
                                WeaveIconFact(Icons.Rounded.Tune, copy("${preview.localRules} 条本地规则"), preview.localRules > 0),
                                WeaveIconFact(WeaveIcons.CloudDown, copy("${preview.ruleSets} 个规则集"), preview.ruleSets > 0),
                                WeaveIconFact(Icons.Rounded.Route, copy("${preview.groups} 个策略组"), preview.groups > 0),
                                WeaveIconFact(WeaveIcons.Policy, copy("${preview.policyPacks} 个策略包"), preview.policyPacks > 0),
                            ),
                            modifier = Modifier.padding(vertical = 6.dp).testTag("backup-preview-facts"),
                        )
                        var scope by remember(preview) { mutableStateOf(WeaveBackup.Scope.ALL) }
                        if (onRestoreScope != null) {
                            val scopes = buildList {
                                add(WeaveBackup.Scope.ALL)
                                if (preview.routes > 0) add(WeaveBackup.Scope.ROUTES)
                                if (preview.localRules > 0) add(WeaveBackup.Scope.LOCAL_RULES)
                                if (preview.routes + preview.localRules > 0) {
                                    add(WeaveBackup.Scope.MERGE_LOCAL)
                                    if (preview.routingConflicts > 0) add(WeaveBackup.Scope.MERGE_BACKUP)
                                }
                            }
                            if (scopes.size > 1) ChoiceChips(scopes, scope, { option ->
                                stringResource(when (option) {
                                    WeaveBackup.Scope.ALL -> R.string.restore_all_scope
                                    WeaveBackup.Scope.LOCAL_RULES -> R.string.restore_rules_scope
                                    WeaveBackup.Scope.ROUTES -> R.string.restore_apps_scope
                                    WeaveBackup.Scope.MERGE_LOCAL -> R.string.merge_local
                                    WeaveBackup.Scope.MERGE_BACKUP -> R.string.merge_incoming
                                })
                            }) { if (!busy) scope = it }
                        }
                        if (scope == WeaveBackup.Scope.MERGE_LOCAL || scope == WeaveBackup.Scope.MERGE_BACKUP) {
                            Text(stringResource(R.string.merge_count, preview.routingConflicts), translate = false,
                                style = MaterialTheme.typography.bodySmall)
                        } else if (scope == WeaveBackup.Scope.ALL) Text(
                            "订阅、规则集和策略包按标识合并；应用分流、策略组、本地规则和设置会被替换。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                        )
                        Button(onClick = { onRestoreScope?.invoke(scope) ?: onConfirmRestore() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("恢复")
                        }
                    }
                }
            }
        }
    }
}

/** Kept for existing call sites; renders through the shared secondary-page state block. */
@Composable
internal fun EmptyState(
    title: String,
    body: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.Add,
) {
    WeaveStateBlock(title = title, message = body, icon = icon, singleStroke = true)
}
