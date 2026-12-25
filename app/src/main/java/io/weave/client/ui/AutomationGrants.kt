package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.InstalledAppRepository
import io.weave.client.core.ipc.AutomationAccess
import io.weave.client.core.ipc.controlId
import io.weave.client.routing.GroupProfileStore
import io.weave.client.subscription.SubscriptionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AutomationGrants() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var picker by rememberSaveable { mutableStateOf(false) }
    var targets by rememberSaveable { mutableStateOf(false) }
    var pendingGrant by rememberToolDraft { mutableStateOf<InstalledApp?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf(emptyList<InstalledApp>()) }
    var grants by remember { mutableStateOf(emptySet<String>()) }
    val title = stringResource(R.string.auto_control)
    val notice = LocalDialogNotice.current
    val copied = stringResource(R.string.share_copied)
    val error = stringResource(R.string.power_failed)
    fun copy(value: String) = notice.show(if (copySensitiveText(context, "Weave", value)) copied else error)

    fun authorize(name: String, allow: Boolean) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { AutomationAccess.set(context, name, allow) } }
            failed = result.isFailure
            if (!failed) grants = if (allow) grants + name else grants - name
            busy = false
            pendingGrant = null
        }
    }

    LaunchedEffect(context, picker) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val installed = InstalledAppRepository(context).listLaunchableApps().filter { it.packageName != context.packageName }
                val granted = installed.map { it.packageName }.filter { AutomationAccess.grant(context, it) != null }.toSet()
                installed.sortedByDescending { it.packageName in granted || it.packageName == "net.dinglisch.android.taskerm" } to granted
            }
        }
        result.onSuccess { (list, allowed) -> apps = list; grants = allowed }
        failed = result.isFailure
    }
    WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
        WeaveActionRow(WeaveIcons.Apps, title, { picker = true }, translateTitle = false,
            supporting = grants.takeIf { it.isNotEmpty() }?.joinToString(), translateSupporting = false)
        if (grants.isNotEmpty()) {
            WeaveActionRow(WeaveIcons.Document, stringResource(R.string.tasker_status_copy),
                { copy(AutomationAccess.uri(context).toString()) }, translateTitle = false,
                supporting = "/control", translateSupporting = false)
            WeaveActionRow(WeaveIcons.Servers, stringResource(R.string.library_exit) + " ID",
                { targets = true }, translateTitle = false)
        }
        if (failed) Text(error, translate = false)
    }
    if (picker || targets) {
        var query by rememberToolDraft { mutableStateOf("") }
        var exits by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
        LaunchedEffect(targets) {
            if (!targets) return@LaunchedEffect
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val profile = GroupProfileStore(context, SubscriptionRepository(context)).read()
                    profile.groups.map { it.name to "group.${it.id}" } + profile.nodes.map { it.displayName to it.controlId() }
                }
            }
            result.onSuccess { exits = it }
            failed = result.isFailure
        }
        WeaveToolScreen(if (targets) stringResource(R.string.library_exit) else title,
            onDismiss = { if (!busy) { targets = false; picker = false } }, secure = true, translateTitle = false) {
            PrivateInput {
                LibrarySearchField(if (targets) stringResource(R.string.library_exit) else stringResource(R.string.app_picker_search),
                    "automation-search", query, { query = boundedSearchInput(it, 120) }, {})
            }
            if (failed) Text(error, translate = false)
            val filteredApps = remember(apps, query) {
                apps.filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
            }
            val filteredExits = remember(exits, query) {
                exits.filter { it.first.contains(query, true) || it.second.contains(query, true) }
            }
            LazyColumn(Modifier.weight(1f).imePadding(), contentPadding = WeavePagePadding) {
                if (targets) items(filteredExits) { (name, id) ->
                    WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
                        WeaveActionRow(WeaveIcons.Document, name, { copy(id) }, supporting = id,
                            translateTitle = false, translateSupporting = false)
                    }
                } else items(filteredApps, key = { it.packageName }) { app ->
                    val name = app.packageName
                    val granted = name in grants
                    WeaveChoiceRow(app.label, granted, {
                        if (granted) authorize(name, false) else pendingGrant = app
                    }, enabled = !busy, supporting = name, translateTitle = false, translateSupporting = false,
                        role = androidx.compose.ui.semantics.Role.Checkbox,
                        modifier = Modifier.testTag("control-$name"))
                }
            }
            pendingGrant?.let { app ->
                WeaveFormSheet(
                    properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
                    onDismissRequest = { pendingGrant = null }, locked = busy,
                    title = { Text(title, translate = false) },
                    text = { Text(app.label + "\n" + app.packageName, translate = false) },
                    confirmButton = {
                        Button(enabled = !busy, onClick = { authorize(app.packageName, true) }) {
                            Text(stringResource(android.R.string.ok), translate = false)
                        }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(enabled = !busy, onClick = { pendingGrant = null }) {
                            Text("取消")
                        }
                    },
                )
            }
        }
    }
}
