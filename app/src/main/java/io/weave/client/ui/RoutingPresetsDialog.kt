package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.data.RoutingPreset
import io.weave.client.data.RoutingPresetOverride
import io.weave.client.data.RoutingPresetSlot
import io.weave.client.data.RoutingPresetSnapshot
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RoutingPresetsDialog(
    load: suspend () -> RoutingPresetSnapshot,
    save: suspend (RoutingPresetSnapshot, RoutingPresetSlot, RoutingPreset) -> Unit,
    apply: (RoutingPresetSnapshot, RoutingPreset, (String?) -> Unit) -> Unit,
    overlayOwner: AppViewModel? = null,
    close: () -> Unit,
) {
    var showOverlay by rememberSaveable { mutableStateOf(false) }
    var yamlReview by rememberSaveable { mutableStateOf(false) }
    val copy = rememberLaneACopy()
    val owned = rememberAppOwnedCopy()
    val scope = rememberCoroutineScope()
    var snapshot by rememberToolDraft { mutableStateOf<RoutingPresetSnapshot?>(null) }
    var source by rememberToolDraft { mutableStateOf<RoutingPreset?>(null) }
    var loadedSlot by rememberToolDraft { mutableStateOf<RoutingPresetSlot?>(null) }
    var draft by rememberToolDraft { mutableStateOf(RoutingPresetOverride()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun edit(next: RoutingPresetOverride = RoutingPresetOverride()) {
        draft = next
        error = null
    }
    suspend fun loadFresh() {
        val latest = load()
        snapshot = latest
        // Opens beside the plan in use, on the other one.
        val other = RoutingPresetSlot.entries.firstOrNull { it in latest.slots && latest.slots[it] != latest.active }
        loadedSlot = other
        source = other?.let(latest.slots::get) ?: latest.active
        edit()
    }
    suspend fun runLocal(action: suspend () -> Unit) {
        busy = true
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "本地方案未能读取或保存，请重新载入。" }
        finally { busy = false }
    }
    LaunchedEffect(Unit) { if (snapshot == null) runLocal { loadFresh() } }
    val current = snapshot
    val target = source?.let(draft::resolve)
    val changes = if (current == null || target == null) emptyList() else current.active.changesTo(target)

    if (showOverlay && overlayOwner != null) {
        ClashOverlayDialog(overlayOwner) { showOverlay = false }
        return
    }
    if (yamlReview) { ExpertRoutingYamlDialog { yamlReview = false }; return }
    WeaveToolScreen(
        title = copy("路由方案"), translateTitle = false, onDismiss = { if (!busy) close() },
        actions = {
            if (current?.previous != null) HeaderActionButton(
                Icons.Rounded.History, copy("载入上一方案"), { if (!busy) { source = current.previous; loadedSlot = null; edit() } },
            )
            if (overlayOwner != null) HeaderActionButton(
                WeaveIcons.Layers, stringResource(R.string.overlay_title), { if (!busy) showOverlay = true },
            )
            HeaderActionButton(WeaveIcons.Document, owned("检查路由 YAML"), { if (!busy) yamlReview = true })
        },
    ) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(WeavePagePadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (current != null && target != null) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RoutingPresetSlot.entries.forEach { slot ->
                        val chosen = loadedSlot == slot
                        val plan = if (chosen) target else current.slots[slot]
                        PresetCard(
                            slot.name, plan, inUse = current.slots[slot] == current.active, chosen = chosen, enabled = !busy,
                            against = current.active, modifier = Modifier.weight(1f).fillMaxHeight().testTag("preset-${slot.name}"),
                        ) {
                            loadedSlot = slot
                            source = current.slots[slot] ?: current.active
                            edit()
                        }
                    }
                }
                WeaveToolSection {
                    PresetRow("运行模式", RoutingMode.entries, current.active.mode, target.mode, { it.label }, !busy) { edit(draft.copy(mode = it)) }
                    PresetRow("国内智能直连", listOf(true, false), current.active.domesticDirect, target.domesticDirect,
                        RoutingPreset.Companion::toggleLabel, !busy) { edit(draft.copy(domesticDirect = it)) }
                    PresetRow("自动节点策略", AutomaticStrategy.entries, current.active.strategy, target.strategy, { it.label }, !busy) {
                        edit(draft.copy(strategy = it))
                    }
                    PresetRow("策略组范围", StrategyScope.entries, current.active.scope, target.scope, { it.label }, !busy) { edit(draft.copy(scope = it)) }
                }
                val slot = loadedSlot
                if (slot != null && current.slots[slot] != target) OutlinedButton(
                    enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("preset-save"),
                    onClick = {
                        scope.launch {
                            runLocal {
                                save(current, slot, target)
                                snapshot = current.copy(slots = current.slots + (slot to target))
                                source = target
                                edit()
                            }
                        }
                    },
                ) { Text("${copy(if (slot in current.slots) "覆盖方案" else "保存到方案")} ${slot.name}", translate = false) }
            }
            error?.let {
                val localized = copy(it)
                Text(if (localized == it) owned(it) else localized, translate = false, color = MaterialTheme.colorScheme.error)
                TextButton(enabled = !busy, onClick = { scope.launch { runLocal { loadFresh() } } }) {
                    Text(copy("重新载入方案"), translate = false)
                }
            }
        }
        Button(
            enabled = !busy && changes.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal, vertical = 14.dp)
                .heightIn(min = WeaveUiTokens.actionHeight).testTag("preset-apply"),
            onClick = {
                if (current == null || target == null) return@Button
                busy = true
                apply(current, target) { message ->
                    busy = false
                    if (message == null) close() else error = message
                }
            },
        ) { Text(copy("切换到此方案") + loadedSlot?.let { " · ${it.name}" }.orEmpty(), translate = false) }
    }
}

/** One saved plan, drawn as the ways it leaves open. A way the plan in use does not share is drawn heavier. */
@Composable
private fun PresetCard(
    name: String, plan: RoutingPreset?, inUse: Boolean, chosen: Boolean, enabled: Boolean, against: RoutingPreset,
    modifier: Modifier, onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(WeaveUiTokens.panelRadius)
    val grey = scheme.outline.copy(alpha = 0.45f)
    val tints = RouteDot.entries.map { routeDotColor(it) }
    Column(
        modifier.clip(shape)
            .background(if (chosen) weaveSelectedColor() else scheme.surface)
            .border(if (chosen) 1.5.dp else 0.5.dp, if (chosen) scheme.primary else scheme.outlineVariant, shape)
            .selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.titleLarge, translate = false)
            if (inUse) Icon(Icons.Rounded.Check, localizedContentDescription("已开启"), Modifier.size(20.dp), tint = scheme.primary)
        }
        Canvas(Modifier.fillMaxWidth().height(96.dp)) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
            val was = against.ways()
            val ways = plan?.ways()
            val rtl = layoutDirection == LayoutDirection.Rtl
            RouteDot.entries.forEach { dot ->
                val slot = if (rtl) 2 - dot.ordinal else dot.ordinal
                val start = Offset(size.width / 2f, 6.dp.toPx())
                val end = Offset(size.width * (0.14f + 0.36f * slot), size.height - 8.dp.toPx())
                val open = ways?.get(dot.ordinal) == true
                val differs = ways != null && ways[dot.ordinal] != was[dot.ordinal]
                val colour = if (open) tints[dot.ordinal] else grey
                val path = Path().apply {
                    moveTo(start.x, start.y)
                    cubicTo(start.x, size.height * 0.55f, end.x, size.height * 0.35f, end.x, end.y)
                }
                drawPath(path, colour, style = Stroke((if (differs) 3.dp else 1.8.dp).toPx(), cap = StrokeCap.Round, pathEffect = if (open) null else dash))
                drawCircle(colour, 4.5.dp.toPx(), end)
            }
            drawCircle(if (ways == null) grey else scheme.onSurface, 5.dp.toPx(), Offset(size.width / 2f, 6.dp.toPx()))
        }
    }
}

/** Whether traffic can leave by the proxy, directly, or be blocked. Without the domestic rule nothing goes direct on its own. */
private fun RoutingPreset.ways(): List<Boolean> = when (mode) {
    RoutingMode.RULE -> listOf(true, domesticDirect, true)
    RoutingMode.GLOBAL -> listOf(true, false, false)
    RoutingMode.DIRECT -> listOf(false, true, false)
}

@Composable
private fun <T> PresetRow(label: String, options: List<T>, before: T, value: T, text: (T) -> String, enabled: Boolean, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val owned = rememberAppOwnedCopy()
    val changed = before != value
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(WeaveUiTokens.radiusSmall))
            .clickable(enabled = enabled, role = Role.Button) { open = true }.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Text(
            (if (changed) owned(text(before)) + " → " else "") + owned(text(value)), translate = false,
            modifier = Modifier.weight(1f), textAlign = TextAlign.End,
            fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal,
            color = if (changed) scheme.primary else scheme.onSurfaceVariant,
        )
    }
    if (open) WeaveSheet({ open = false }, title = label) {
        Column(Modifier.selectableGroup()) {
            options.forEach { option ->
                WeaveChoiceRow(title = text(option), selected = option == value, onClick = { open = false; select(option) })
            }
        }
    }
}
