package io.weave.client.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.MainActivity
import io.weave.client.R
import io.weave.client.core.ipc.controlId
import io.weave.client.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import java.util.UUID

internal data class LauncherEntry(val id: String, val node: ProxyNode?)

internal fun launcherFavorites(nodes: List<ProxyNode>, favorites: Set<String>, sources: Set<String>): List<LauncherEntry> {
    if (favorites.isEmpty() || sources.isEmpty() || nodes.isEmpty()) return emptyList()
    return nodes.asSequence().filter {
        it.subscriptionId in sources && "${it.subscriptionId}/${it.id}" in favorites && !it.hidden
    }.map { node ->
        LauncherEntry("wv-" + UUID.nameUUIDFromBytes(node.controlId().encodeToByteArray()), node)
    }.distinctBy { it.id }.toList()
}

internal fun launcherEntries(mode: String, available: List<LauncherEntry>, slots: Int): List<LauncherEntry> {
    if (slots <= 0 || mode == "off") return emptyList()
    val scene = LauncherEntry("wv-profiles", null)
    if (mode == scene.id) return listOf(scene)
    val first = available.find { it.id == mode } ?: return emptyList()
    return (listOf(first, scene) + available.filterNot { it.id == mode }).take(slots)
}

/** Explicit opt-in because Android shares labels with the launcher. Intents carry only opaque IDs. */
internal class LauncherExits(private val context: Context) {
    private val settings by lazy { context.getSharedPreferences("launcher_exits", Context.MODE_PRIVATE) }
    private val manager by lazy { context.getSystemService(ShortcutManager::class.java) }
    val selection = MutableStateFlow("off")
    val choices = MutableStateFlow<List<LauncherEntry>>(emptyList())
    val published = MutableStateFlow<List<LauncherEntry>?>(null)
    val failed = MutableStateFlow(false)

    fun select(mode: String) {
        settings.edit().putString("mode", mode).apply()
        selection.value = mode
    }

    suspend fun observe(nodes: StateFlow<List<ProxyNode>>, favorites: StateFlow<Set<String>>,
        sources: StateFlow<List<Subscription>>) = withContext(Dispatchers.IO) {
        selection.value = settings.getString("mode", "off") ?: "off"
        combine(nodes, favorites, sources, selection) { catalog, starred, subscriptions, mode ->
            val enabled = subscriptions.filter { it.enabled && it.hasRuntimePayload }.mapTo(hashSetOf()) { it.id }
            val available = launcherFavorites(catalog, starred, enabled)
            choices.value = available
            mode to available
        }.distinctUntilChanged().collect { (mode, available) ->
            val entries = runCatching {
                val room = manager.maxShortcutCountPerActivity - manager.manifestShortcuts.size
                launcherEntries(mode, available, room)
            }.getOrDefault(emptyList())
            published.value = entries
            val result = runCatching { publish(entries) }
            failed.value = result.isFailure || (mode != "off" && entries.isEmpty())
            if (entries.isEmpty() && mode != "off" && mode != "wv-profiles" && available.none { it.id == mode }) {
                if (selection.value == mode) select("off")
            }
        }
    }

    private fun publish(entries: List<LauncherEntry>) {
        val wanted = entries.map { it.id }.toSet()
        val dynamic = manager.dynamicShortcuts
        val pinned = manager.pinnedShortcuts.filter { it.id.startsWith("wv-") }
        val stale = (dynamic + pinned).filter { it.isEnabled && it.id.startsWith("wv-") && it.id !in wanted }
        if (stale.isNotEmpty()) manager.disableShortcuts(stale.map { it.id }.distinct())
        if (entries.isEmpty()) return
        val shortcuts = entries.mapIndexed { index, entry ->
            val label = entry.node?.displayName ?: context.getString(R.string.network_profiles)
            ShortcutInfo.Builder(context, entry.id).setRank(index)
                .setShortLabel(label.take(40).dropLastWhile { it.isHighSurrogate() })
                .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_connect))
                .setIntent(Intent(context, MainActivity::class.java).setAction(ACTION).putExtra("shortcut", entry.id))
                .build()
        }
        val reenabled = pinned.filter { !it.isEnabled && it.id in wanted }
        if (reenabled.isNotEmpty()) manager.enableShortcuts(reenabled.map { it.id })
        if (shortcuts.any { next -> dynamic.none { it.id == next.id && it.shortLabel == next.shortLabel && it.rank == next.rank } }) {
            check(manager.setDynamicShortcuts(shortcuts))
        }
    }

    companion object { const val ACTION = "io.weave.client.action.LAUNCH_FAVORITE" }
}

@Composable
internal fun LauncherSettings(activity: MainActivity, close: () -> Unit) {
    val shortcuts = activity.launcherExits ?: return
    val mode by shortcuts.selection.collectAsStateWithLifecycle()
    val choices by shortcuts.choices.collectAsStateWithLifecycle()
    val failed by shortcuts.failed.collectAsStateWithLifecycle()
    WeavePage(stringResource(R.string.auto_shortcuts), close, secure = true, translateTitle = false) {
        Text(
            stringResource(R.string.auto_shortcuts_scope), translate = false,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChoiceChips(listOf("off", "wv-profiles"), mode, {
            stringResource(if (it == "off") R.string.net_off else R.string.network_profiles)
        }) { shortcuts.select(it) }
        choices.forEach { choice ->
            WeaveChoiceRow(requireNotNull(choice.node).displayName, mode == choice.id,
                { shortcuts.select(choice.id) }, translateTitle = false)
        }
        if (failed) Text(stringResource(R.string.power_failed), translate = false)
    }
}

@Composable
internal fun LauncherDestination(id: String, model: AppViewModel, base: NetworkPreferences, close: () -> Unit) {
    val entries by model.launcherExits.published.collectAsStateWithLifecycle()
    val epoch by model.groupProfileEpoch.collectAsStateWithLifecycle()
    if (entries == null) return
    val entry = entries?.singleOrNull { it.id == id }
    var failed by remember(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    val node = entry?.node
    if (entry != null && node == null) {
        NetworkProfilesScreen(base, close)
        return
    }
    WeaveDialog(
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.action_choose_exit), translate = false) },
        text = { Text(if (failed || node == null) stringResource(R.string.power_missing) else node.displayName,
            translate = false, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
        confirmButton = {
            if (node != null && !failed) Button(enabled = !busy && epoch != null, onClick = {
                val current = epoch ?: return@Button
                busy = true
                model.setDefaultRouteTarget(current, RouteTarget(RouteKind.FIXED, node.displayName, node.subscriptionId, node.id)) {
                    busy = false
                    if (it.isSuccess) close() else failed = true
                }
            }) { Text(stringResource(R.string.power_apply), translate = false) }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("取消") } },
    )
}
