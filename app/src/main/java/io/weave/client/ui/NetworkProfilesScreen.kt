package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import android.content.pm.PackageManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.InstalledAppRepository
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.AppRouteStore
import io.weave.client.core.engine.MihomoFeatureCompiler
import io.weave.client.data.NetworkProfileStore
import io.weave.client.data.TrustedLanStore
import io.weave.client.domain.*
import io.weave.client.routing.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class NetworkChoices(
    val apps: List<InstalledApp>, val groups: List<CustomProxyGroup>,
    val blocked: Set<String>, val trusted: Boolean,
)

internal data class NetworkProfileSaveReceipt(
    val snapshot: NetworkProfileStore.Snapshot, val needsReconnect: Boolean = false,
)

@Composable
internal fun NetworkProfilesScreen(base: NetworkPreferences, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { NetworkProfileStore(app) }
    key(app) {
        NetworkProfilesEditor(base, load = {
            withContext(Dispatchers.IO) {
                store.read() to NetworkChoices(
                    InstalledAppRepository(app).listLaunchableApps().filterNot { it.packageName == app.packageName },
                    CustomProxyGroupStore(app).list(),
                    AppRouteStore(app).load().filter { it.target.kind == RouteKind.BLOCK }.mapTo(hashSetOf()) { it.packageName },
                    TrustedLanStore(app).policy().wifi != null,
                )
            }
        }, commit = { expected, config, options ->
            withContext(Dispatchers.IO) {
                val identified = ruleOwnersIdentified(config.appRules.map { it.app }.filter(String::isNotEmpty), options.blocked) { name ->
                    try {
                        app.packageManager.getPackagesForUid(app.packageManager.getPackageUid(name, 0)).orEmpty().toList()
                    } catch (_: PackageManager.NameNotFoundException) {
                        null
                    }
                }
                if (!identified) throw AppIdentityConflict()
                currentCoroutineContext().ensureActive()
                val persisted = store.saveWithReceipt(expected, config)
                // The user already committed this exact draft. Request the existing in-service
                // reload even if the editor leaves while the storage call is returning to Main.
                val needsReconnect = try {
                    WeaveVpnService.reloadAfterSave(app)
                    false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    true
                }
                NetworkProfileSaveReceipt(persisted, needsReconnect)
            }
        }, close = close)
    }
}

@Composable
internal fun NetworkProfilesEditor(
    base: NetworkPreferences,
    load: suspend () -> Pair<NetworkProfileStore.Snapshot, NetworkChoices>,
    commit: suspend (NetworkProfileStore.Snapshot, NetworkProfiles, NetworkChoices) -> NetworkProfileSaveReceipt,
    close: () -> Unit,
) {
    var snapshot by rememberToolDraft { mutableStateOf<NetworkProfileStore.Snapshot?>(null) }
    var choices by rememberToolDraft { mutableStateOf<NetworkChoices?>(null) }
    var draft by rememberToolDraft { mutableStateOf(NetworkProfiles()) }
    var url by rememberToolDraft { mutableStateOf("") }
    var failure by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var needsReconnect by remember { mutableStateOf(false) }
    var savedEarlierVersion by remember { mutableStateOf(false) }
    val pager = rememberPagerState { 4 }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        if (snapshot != null) return@LaunchedEffect
        try {
            val (loaded, options) = load()
            currentCoroutineContext().ensureActive()
            choices = options
            snapshot = loaded
            draft = loaded.profiles.copy(appRules = loaded.profiles.appRules.filter { it.until == 0L || it.until > System.currentTimeMillis() })
            url = draft.healthUrl
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { failure = R.string.net_error }
    }
    val validUrl = remember(url) { NetworkProfiles.validHealthUrl(url.trim()) }
    val changed = snapshot?.profiles?.let { !validUrl || it != draft.copy(healthUrl = url.trim()) } == true
    fun save() {
        val expected = snapshot ?: return
        val options = choices ?: return
        val address = url.trim()
        if (saving || !NetworkProfiles.validHealthUrl(address)) return
        val next = draft.copy(healthUrl = address)
        if (next == expected.profiles) return
        saving = true
        failure = 0
        savedEarlierVersion = false
        scope.launch {
            try {
                val receipt = try {
                    commit(expected, next, options)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: AppIdentityConflict) {
                    currentCoroutineContext().ensureActive()
                    failure = R.string.net_conflict
                    return@launch
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    failure = R.string.net_error
                    return@launch
                }
                // A retired screen must not apply a confirmation to, or close, a new editor.
                currentCoroutineContext().ensureActive()
                val persisted = receipt.snapshot
                snapshot = persisted
                // healthUrl is edited separately; rebase only its saved value in the draft.
                draft = draft.copy(healthUrl = persisted.profiles.healthUrl)
                val currentAddress = url.trim()
                val newerEdits = !NetworkProfiles.validHealthUrl(currentAddress) ||
                    draft.copy(healthUrl = currentAddress) != persisted.profiles
                savedEarlierVersion = newerEdits
                // Reload status belongs to the last persisted revision, not the unsaved draft.
                needsReconnect = receipt.needsReconnect
                if (!needsReconnect && !newerEdits) close()
            } finally { saving = false }
        }
    }
    WeaveToolScreen(stringResource(R.string.network_profiles), onDismiss = { if (!saving) close() }, secure = true,
        actions = {
            TextButton(onClick = ::save, enabled = !saving && validUrl && changed,
                modifier = Modifier.monetActionPaper().testTag("profile-save")) {
                Text(stringResource(R.string.net_save), translate = false)
            }
        },
    ) {
        if (failure != 0) Text(stringResource(failure), Modifier.padding(horizontal = 20.dp),
            color = MaterialTheme.colorScheme.error, translate = false)
        if (needsReconnect) Text(stringResource(R.string.net_reconnect), Modifier.padding(horizontal = 20.dp),
            color = MaterialTheme.colorScheme.error, translate = false)
        if (savedEarlierVersion && changed) {
            Text(stringResource(R.string.net_saved_newer_draft),
                Modifier.padding(horizontal = 20.dp).testTag("profile-save-earlier-receipt"),
                style = MaterialTheme.typography.bodySmall, translate = false)
        }
        val options = choices ?: return@WeaveToolScreen
        val labels = listOf(stringResource(R.string.net_scene), stringResource(R.string.net_apps), "DNS", stringResource(R.string.net_probes))
        WeaveSegmentedTabs(
            labels, pager.currentPage, { scope.launch { pager.animateScrollToPage(it) } },
            Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal, vertical = 8.dp),
            testTags = labels.indices.map { "network-page-$it" },
        )
        if (!validUrl && pager.currentPage != 3) {
            TextButton(onClick = { scope.launch { pager.animateScrollToPage(3) } }) {
                Text(stringResource(R.string.net_invalid_url), color = MaterialTheme.colorScheme.error, translate = false)
            }
        }
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        HorizontalPager(pager, Modifier.weight(1f).testTag("network-pages"), verticalAlignment = Alignment.Top, beyondViewportPageCount = 1) { index ->
            val change: (NetworkProfiles) -> Unit = { draft = it; failure = 0 }
            if (index == 1) {
                AppExceptions(options, draft, update = change)
                return@HorizontalPager
            }
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (index) {
                    0 -> SceneSettings(base, options.trusted, draft, change)
                    2 -> ResolverRules(draft, change)
                    3 -> ProbeSettings(draft, change, url, validUrl) { url = it; failure = 0 }
                }
            }
        }
    }
}

private class AppIdentityConflict : Exception()

@Composable
private fun linkTitle(link: LinkClass) = stringResource(when (link) {
    LinkClass.WIFI -> R.string.net_wifi
    LinkClass.METERED -> R.string.net_metered
    LinkClass.CELLULAR -> R.string.net_cell
    LinkClass.TRUSTED -> R.string.net_trusted
    else -> R.string.net_any
})

@Composable
internal fun NetworkRow(
    label: String, value: String, actionLabel: Int = R.string.net_delete,
    remaining: Float? = null, onAction: (() -> Unit)? = null,
) {
    Surface(shape = RoundedCornerShape(WeaveUiTokens.radiusLarge), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (remaining != null) {
                CircularProgressIndicator(progress = { remaining }, modifier = Modifier.size(28.dp).testTag("rule-remaining"),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant, strokeWidth = 3.dp)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label, translate = false)
                Text(value, translate = false, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (onAction != null) TextButton(onClick = onAction) { Text(stringResource(actionLabel), translate = false) }
        }
    }
}

@Composable
internal fun ControlSwitch(title: String, active: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(active, enabled = enabled, role = Role.Switch, onValueChange = rememberToggleFeedback(change)),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), translate = false)
        WeaveSwitch(checked = active, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun <T> ScenePicker(
    title: String, options: List<T>, selected: T,
    describe: @Composable (T) -> String, select: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(role = Role.Button) { open = true },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f), translate = false, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.widthIn(max = 174.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(describe(selected), Modifier.weight(1f, fill = false), translate = false,
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Icon(Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { value ->
                DropdownMenuItem(text = {
                    Text(describe(value), translate = false, color = if (value == selected)
                        MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }, onClick = { open = false; select(value) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChoiceChips(
    choices: List<T>, current: T, label: @Composable (T) -> String,
    enabled: Boolean = true, select: (T) -> Unit,
) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (value in choices) FilterChip(current == value, { select(value) }, label = { Text(label(value), translate = false) }, enabled = enabled)
    }
}

private const val STRANDS = 13

private fun links(trusted: Boolean) = buildList {
    add(LinkClass.WIFI)
    add(LinkClass.CELLULAR)
    add(LinkClass.METERED)
    if (trusted) add(LinkClass.TRUSTED)
}

@Composable
internal fun SceneSettings(base: NetworkPreferences, trusted: Boolean, profiles: NetworkProfiles, update: (NetworkProfiles) -> Unit) {
    var key by rememberSaveable { mutableStateOf(LinkClass.WIFI) }
    val scene = profiles.scenes[key]
    val owned = rememberAppOwnedCopy()
    val current = stringResource(R.string.net_current)
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(76.dp)) {
        // One bundle from the phone; its far end is shaped by the kind of link.
        val inset = 2.dp.toPx()
        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
        fun x(at: Float) = (if (rtl) 1f - at else at) * (size.width - inset * 2) + inset
        repeat(STRANDS) { i ->
            val part = i / (STRANDS - 1f)
            val across = part * 2f - 1f
            val end = when (key) {
                LinkClass.WIFI -> 0.86f + 0.14f * kotlin.math.sqrt(1f - across * across)
                LinkClass.CELLULAR -> 0.72f + 0.07f * (i * 5 / STRANDS)
                else -> 1f
            }
            val y = size.height * (0.06f + 0.88f * part)
            val line = Path().apply {
                moveTo(x(0f), size.height / 2f)
                cubicTo(x(0.34f), size.height / 2f, x(0.42f), y, x(end), y)
            }
            drawPath(line, color.copy(alpha = 0.65f), style = Stroke(0.9.dp.toPx()))
            drawCircle(color, 1.8.dp.toPx(), Offset(x(end), y))
        }
        drawCircle(color, 3.dp.toPx(), Offset(x(0f) + if (rtl) -inset else inset, size.height / 2f))
    }
    ChoiceChips(links(trusted || LinkClass.TRUSTED in profiles.scenes), key, { linkTitle(it) }) { key = it }
    fun put(item: NetworkScene?) = update(profiles.copy(scenes = if (item == null) profiles.scenes - key else profiles.scenes + (key to item)))
    ControlSwitch(stringResource(R.string.net_scene_active), scene != null) {
        put(if (it) NetworkScene(base.automaticStrategy, null, base.strategyScope, base.domesticDirect, 0) else null)
    }
    Text(stringResource(if (key == LinkClass.TRUSTED) R.string.net_pinned else R.string.net_scene_detail),
        style = MaterialTheme.typography.bodySmall, translate = false)
    if (scene != null) {
        LiquidGlassPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                ScenePicker(owned("自动节点策略"), AutomaticStrategy.entries, scene.strategy, { owned(it.label) }) {
                    put(scene.copy(strategy = it))
                }
                ScenePicker(owned("策略组范围"), StrategyScope.entries, scene.scope, { owned(it.label) }) {
                    put(scene.copy(scope = it))
                }
                ControlSwitch(owned("国内智能直连"), scene.domesticDirect) { put(scene.copy(domesticDirect = it)) }
                ScenePicker("DNS", listOf(null) + DnsProfile.entries.filterNot { it == DnsProfile.CUSTOM }, scene.dns,
                    { it?.let { value -> owned(value.label) } ?: current }) { put(scene.copy(dns = it)) }
                ScenePicker(stringResource(R.string.net_interval), listOf(0, 60, 180, 300, 900), scene.intervalSeconds,
                    { if (it == 0) current else "$it s" }) { put(scene.copy(intervalSeconds = it)) }
            }
        }
    }
}

internal fun findExceptionApps(apps: List<InstalledApp>, query: String): List<InstalledApp> {
    val term = query.trim()
    if (term.isEmpty()) return emptyList()
    val needle = CaseFoldNeedle(term)
    return buildList {
        for (app in apps) {
            if (needle.foundIn(app.label) || needle.foundIn(app.packageName)) {
                add(app)
                if (size == 12) break
            }
        }
    }
}

@Composable
private fun RuleButton(
    tag: String, valid: Boolean, replacing: Boolean, count: Int, limit: Int, apply: () -> Unit,
) {
    val full = !replacing && count >= limit
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Button(modifier = Modifier.testTag(tag), enabled = valid && !full, onClick = apply) {
            Text(stringResource(if (replacing) R.string.net_replace else R.string.net_add), translate = false)
        }
        if (full) {
            Text(stringResource(R.string.net_rules_full, limit), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                translate = false)
        }
    }
}

@Composable
internal fun AppExceptions(
    options: NetworkChoices,
    profiles: NetworkProfiles,
    clockRead: (android.content.Context) -> RuleClock = { RuleClock.now(it) },
    update: (NetworkProfiles) -> Unit,
) {
    val context = LocalContext.current
    var query by rememberToolDraft { mutableStateOf("") }
    var anyApp by rememberSaveable { mutableStateOf(false) }
    var app by rememberToolDraft { mutableStateOf<InstalledApp?>(null) }
    var domain by rememberToolDraft { mutableStateOf("") }
    var all by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf(LinkClass.ANY) }
    var target by rememberSaveable { mutableStateOf(DestinationAction.DEFAULT) }
    var group by rememberSaveable { mutableStateOf(options.groups.firstOrNull()?.id) }
    var mins by rememberSaveable { mutableIntStateOf(0) }
    var clockUnavailable by rememberSaveable { mutableStateOf(false) }
    val names = remember(options) { options.apps.associate { it.packageName to it.label } }
    val actions = mapOf(
        DestinationAction.DEFAULT to stringResource(R.string.net_auto),
        DestinationAction.DIRECT to stringResource(R.string.net_direct),
        DestinationAction.REJECT to stringResource(R.string.net_block),
        DestinationAction.GROUP to rememberAppOwnedCopy()("自定义策略组"),
    )
    val chosen = app.takeUnless { anyApp }
    val owner = chosen?.packageName.orEmpty()
    val timed = profiles.appRules.any { it.until > 0 }
    val now by produceState<RuleClock?>(null, profiles.appRules) {
        while (timed) {
            val clock = withContext(Dispatchers.IO) { clockRead(context) }
            value = clock
            val next = profiles.appRules.map { it.remaining(clock) }.filter { it in 1 until Long.MAX_VALUE }.minOrNull() ?: break
            kotlinx.coroutines.delay(minOf(next, 15_000))
        }
    }
    val host = if (all && !anyApp) "" else remember(domain) { domainSuffixOrNull(domain) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.net_rule_detail), translate = false, style = MaterialTheme.typography.bodySmall)
                ChoiceChips(listOf(false, true), anyApp,
                    { stringResource(if (it) R.string.rule_any_app else R.string.net_apps) }) {
                    anyApp = it
                    if (it && mins == 0) mins = 15
                }
                if (!anyApp && chosen == null) {
                    PrivateInput {
                        OutlinedTextField(query, { query = boundedSearchInput(it, 100) }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text(stringResource(R.string.net_package), translate = false) })
                    }
                    val found = remember(options, query) { findExceptionApps(options.apps, query) }
                    for (item in found) {
                        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { app = item }.padding(8.dp)) {
                            Text(item.label, translate = false)
                            Text(item.packageName, style = MaterialTheme.typography.bodySmall, translate = false)
                        }
                    }
                    return@Column
                }
                if (chosen != null) NetworkRow(chosen.label, owner, R.string.net_reselect) { app = null }
                if (owner in options.blocked) {
                    Text(stringResource(R.string.net_conflict), translate = false)
                    return@Column
                }
                if (!anyApp) ControlSwitch(stringResource(R.string.net_all_hosts), all) { all = it }
                if (!all || anyApp) DomainField(domain, host) { domain = it }
                ChoiceChips(listOf(LinkClass.ANY) + links(options.trusted), link, { linkTitle(it) }) { link = it }
                ChoiceChips(actions.keys.filter { it != DestinationAction.GROUP || group != null }, target,
                    { actions.getValue(it) }) { target = it }
                if (target == DestinationAction.GROUP) {
                    ChoiceChips(options.groups.map { it.id }, group, { key -> options.groups.first { it.id == key }.name }) { group = it }
                }
                RuleDurationChoices(mins, allowPermanent = !anyApp) { mins = it }
                val existing = profiles.appRules.indexOfFirst {
                    it.app == owner && it.domain == host && it.link == link &&
                        it.type == LocalRuleType.DOMAIN_SUFFIX && (it.until > 0) == (mins != 0)
                }
                if (clockUnavailable && mins != 0) {
                    Text(stringResource(R.string.power_failed), modifier = Modifier.testTag("rule-clock-unavailable"),
                        color = MaterialTheme.colorScheme.error, translate = false)
                }
                RuleButton("app-rule-apply", host != null, existing >= 0, profiles.appRules.size, NetworkProfiles.MAX_APP_RULES) {
                    val clock = clockRead(context)
                    if (!clock.canCreateDeadline(mins)) {
                        clockUnavailable = true
                        return@RuleButton
                    }
                    clockUnavailable = false
                    val rule = AppDomainRule(owner, requireNotNull(host), target, link,
                        group.takeIf { target == DestinationAction.GROUP }, clock.deadline(mins), clock.takeIf { mins != 0 })
                    update(profiles.copy(appRules = profiles.appRules.withRule(existing, rule)))
                    app = null
                    query = ""
                    domain = ""
                    all = false
                }
            }
        }
        items(profiles.appRules, key = { "${it.app}/${it.type}/${it.domain}/${it.link}/${it.until > 0}" }) { row ->
            val clock = now
            val left = if (clock == null || row.until == 0L) null else row.remaining(clock)
            if (left == 0L) return@items
            val fraction = row.created?.let { start -> left?.toFloat()?.div(row.until - start.wall) }
            val name = row.pinned?.label ?: options.groups.find { it.id == row.group }?.name
                ?: actions.getValue(if (row.group != null) DestinationAction.REJECT else row.action)
            val ownerName = if (row.app.isEmpty()) stringResource(R.string.rule_any_app) else names[row.app] ?: row.app
            val prefix = if (row.type == LocalRuleType.DOMAIN_SUFFIX && row.domain.isNotEmpty()) "+." else ""
            NetworkRow(ownerName, "$prefix${row.domain.ifBlank { "*" }} → $name · ${linkTitle(row.link)}", remaining = fraction) {
                update(profiles.copy(appRules = profiles.appRules - row))
            }
        }
    }
}

private fun <T> List<T>.withRule(index: Int, rule: T): List<T> =
    if (index < 0) this + rule else toMutableList().apply { this[index] = rule }

private fun domainSuffixOrNull(domain: String): String? {
    if (domain.isBlank()) return null
    return try {
        normalizedSuffix(domain)
    } catch (_: IllegalArgumentException) {
        null
    }
}

@Composable
private fun DomainField(domain: String, host: String?, change: (String) -> Unit) {
    val invalid = domain.isNotBlank() && host == null
    PrivateInput {
        OutlinedTextField(domain, change, Modifier.fillMaxWidth(), singleLine = true, isError = invalid,
            supportingText = if (invalid) {
                { Text(stringResource(R.string.net_invalid_domain), translate = false) }
            } else null,
            label = { Text(stringResource(R.string.net_domain), translate = false) }, placeholder = { Text("example.org", translate = false) })
    }
}

@Composable
internal fun ResolverRules(profiles: NetworkProfiles, update: (NetworkProfiles) -> Unit) {
    var domain by rememberToolDraft { mutableStateOf("") }
    var real by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<DnsProfile?>(null) }
    var servers by rememberToolDraft { mutableStateOf("") }
    val current = stringResource(R.string.net_current)
    val owned = rememberAppOwnedCopy()
    val host = remember(domain) { domainSuffixOrNull(domain) }
    DomainField(domain, host) { domain = it }
    ControlSwitch(stringResource(R.string.net_real), real) { real = it }
    ScenePicker("DNS", listOf(null) + DnsProfile.entries, selected,
        { it?.let { value -> owned(value.label) } ?: current }) { selected = it }
    val custom = selected == DnsProfile.CUSTOM
    val addresses = remember(servers) { DnsOverride.normalizedServers(servers) }
    if (custom) {
        val invalid = servers.isNotBlank() && addresses == null
        PrivateInput {
            OutlinedTextField(servers, { servers = it.take(MihomoFeatureCompiler.MAX_CUSTOM_DNS_INPUT) },
                Modifier.fillMaxWidth().testTag("dns-rule-servers"), maxLines = 6, isError = invalid,
                supportingText = if (invalid) {
                    { Text(stringResource(R.string.net_dns_servers_invalid), translate = false) }
                } else null,
                label = { Text(stringResource(R.string.net_dns_servers), translate = false) },
                placeholder = { Text("https://dns.example.org/dns-query", translate = false) })
        }
    }
    val existing = profiles.dns.indexOfFirst { it.domain == host }
    RuleButton("dns-rule-apply", host != null && (real || selected != null) && (!custom || addresses != null), existing >= 0,
        profiles.dns.size, NetworkProfiles.MAX_DNS_RULES) {
        val rule = DnsOverride(requireNotNull(host), selected, real, if (custom) requireNotNull(addresses) else "")
        update(profiles.copy(dns = profiles.dns.withRule(existing, rule)))
        domain = ""
    }
    ActiveDnsPanel(host)
    for (row in profiles.dns) {
        val name = row.servers.lineSequence().first().ifEmpty { null } ?: row.resolver?.let { owned(it.label) } ?: current
        NetworkRow(row.domain, if (row.realAddress) "$name · IP" else name) { update(profiles.copy(dns = profiles.dns - row)) }
    }
}

@Composable
private fun ProbeSettings(
    profiles: NetworkProfiles, update: (NetworkProfiles) -> Unit, url: String, validUrl: Boolean, setUrl: (String) -> Unit,
) {
    PrivateInput {
        OutlinedTextField(url, setUrl, Modifier.fillMaxWidth(), singleLine = true, isError = !validUrl,
            supportingText = if (!validUrl) {
                { Text(stringResource(R.string.net_invalid_url), translate = false) }
            } else null,
            label = { Text(stringResource(R.string.net_url), translate = false) })
    }
    Text(stringResource(R.string.net_hysteresis), translate = false)
    ChoiceChips(listOf(30, 80, 150, 300), profiles.tolerance, { "$it ms" }) { update(profiles.copy(tolerance = it)) }
    ControlSwitch(stringResource(R.string.net_quiet), profiles.quietHours) {
        update(profiles.copy(quietHours = it))
    }
    if (profiles.quietHours) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (first in listOf(true, false)) {
                val hours = (0..23).filter { it != if (first) profiles.quietEnd else profiles.quietStart }
                Box(Modifier.weight(1f)) {
                    ScenePicker(stringResource(if (first) R.string.schedule_from else R.string.schedule_until), hours, if (first) profiles.quietStart else profiles.quietEnd,
                        { "%02d:00".format(it) }) {
                        update(if (first) profiles.copy(quietStart = it) else profiles.copy(quietEnd = it))
                    }
                }
            }
        }
    }
    Text(stringResource(R.string.net_sample), translate = false)
    ChoiceChips(listOf(0, 1, 2, 4), profiles.sampleMiB, { if (it == 0) stringResource(R.string.net_off) else "$it MiB" }) {
        update(profiles.copy(sampleMiB = it))
    }
}

@Composable
internal fun RuleDurationChoices(minutes: Int, allowPermanent: Boolean, choose: (Int) -> Unit) {
    val times = listOf(15, 60, RuleClock.END_OF_DAY)
    ChoiceChips(if (allowPermanent) listOf(0) + times else times, minutes, {
        stringResource(when (it) {
            0 -> R.string.net_hold
            15 -> R.string.rule_quarter
            60 -> R.string.rule_hour
            else -> R.string.rule_today
        })
    }, select = choose)
}
