package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import io.weave.client.R
import io.weave.client.data.AppRouteStore
import io.weave.client.data.ProfileStorage
import io.weave.client.data.RuntimeSettingsStore
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.weave.client.subscription.ExactNodeReview
import io.weave.client.subscription.ReviewNodeTags
import io.weave.client.subscription.SubscriptionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class TagReceipt(val group: List<ExactNodeReview.Origin>, val label: String?)

@Composable
internal fun ExactNodeReviewDialog(close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val repo = remember(context) { lazy { SubscriptionRepository(context) } }
    var report by remember { mutableStateOf<ExactNodeReview.Report?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var receipt by remember { mutableStateOf<TagReceipt?>(null) }
    var group by remember { mutableStateOf<List<ExactNodeReview.Origin>?>(null) }
    var details by remember { mutableStateOf<List<ExactNodeReview.Origin>?>(null) }
    var bindings by remember { mutableStateOf<ExactNodeBindings?>(null) }
    var draft by remember { mutableStateOf("") }
    var draftEdited by remember { mutableStateOf(false) }

    suspend fun reload() {
        reading = true
        failed = false
        try {
            val (current, references) = withContext(Dispatchers.IO) {
                val current = repo.value.exactNodeReview()
                val references = if (current.groups.isEmpty()) null else try {
                    ProfileStorage.access(context) {
                        val settings = RuntimeSettingsStore(context)
                        ExactNodeBindings(ProfileStorage.restoreEpoch(context), settings.favoriteNodeIds(),
                            settings.defaultRouteTarget(), AppRouteStore(context).snapshot().asSequence().map { it.target })
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null } // An unreadable binding index does not hide the duplicate report.
                current to references
            }
            bindings = references
            report = current
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { report = null; failed = true }
        finally { reading = false }
    }
    LaunchedEffect(Unit) { reload() }
    fun mutate(entries: List<ExactNodeReview.Origin>, label: String?, undo: Boolean) {
        busy = true
        message = null
        scope.launch {
            try {
                repo.value.changeExactNodeTags(entries, label, undo)
                receipt = if (undo) null else TagReceipt(entries, label)
                message = if (undo) "已撤回标签改动" else "本地标签已保存"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (undo) receipt = null
                message = "无法保存标签，请刷新后重试"
            } finally {
                busy = false
                group = null
            }
            reload()
        }
    }

    details?.let { entries ->
        ExactBindingPreview(entries, bindings, close = { details = null }, edit = {
            draft = ReviewNodeTags.initialBatchDraft(entries.map { it.identity?.label })
            draftEdited = false
            details = null
            group = entries
        })
        return
    }

    val active = group
    if (active != null) {
        val valid = remember(draft) { runCatching { ReviewNodeTags.normalize(draft) } }
        val label = valid.getOrNull()
        val labels = remember(active) { active.map { it.identity?.label } }
        val identitiesPresent = remember(active) { active.all { it.identity != null } }
        val canSave = identitiesPresent && valid.isSuccess &&
            ReviewNodeTags.batchChanges(labels, label, draftEdited)
        val mixedLabels = remember(labels) { labels.any { it != labels.firstOrNull() } }
        val canClearMixed = !draftEdited && mixedLabels
        fun cancel() { if (!busy) group = null }
        WeaveDialog(onDismissRequest = ::cancel, title = { Text("批量编辑本地标签") }, text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("只给下列节点写标签，不改节点名称或连接。留空可移除标签。")
                    OutlinedTextField(draft, {
                        val next = it.take(65)
                        if (next != draft) draftEdited = true
                        draft = next
                    }, modifier = Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text("本地标签") }, enabled = !busy,
                        isError = valid.isFailure, supportingText = if (valid.isFailure) {
                            { Text("标签限 32 字，可用字母、数字和常用分隔符。") }
                        } else null)
                }
                if (canClearMixed) item {
                    TextButton(enabled = !busy, onClick = { draftEdited = true }) { Text("清空全部标签") }
                }
                items(active) { origin ->
                    Column {
                        Text(origin.nodeLabel, translate = false, style = MaterialTheme.typography.titleSmall)
                        Text(listOfNotNull(origin.sourceLabel, origin.identity?.label).joinToString(" · "),
                            translate = false, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }, confirmButton = {
            TextButton(enabled = canSave && !busy, onClick = { mutate(active, label, false) }) {
                Text(if (label == null) "移除标签" else "保存")
            }
        }, dismissButton = { TextButton(enabled = !busy, onClick = ::cancel) { Text("取消") } })
        return
    }

    val result = report
    val term = query.trim()
    val hasLabels = remember(result) { result?.groups?.any { g -> g.any { it.identity?.label != null } } == true }
    val groups = when {
        result == null -> emptyList()
        term.isEmpty() -> result.groups
        else -> {
            val owner = remember(result, term) { Any() }
            val filter = remember(owner) { { check: () -> Unit -> filterExactTagGroups(result.groups, term, check) } }
            rememberNodeProjection(result.examined, owner, filter, debounceMillis = 75)
        }
    }
    WeaveDialog(onDismissRequest = { if (!busy) close() }, title = { Text("相同节点") }, text = {
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Text("仅合并显示完全相同的配置；原订阅、收藏和路由不变。") }
            message?.let { info -> item { Text(info) } }
            receipt?.let { written ->
                item { TextButton(enabled = !busy && !reading, onClick = { mutate(written.group, written.label, true) }) { Text("撤回标签改动") } }
            }
            if (result == null) item {
                Column {
                    Text(if (failed) "无法读取节点" else "正在读取")
                    if (failed) TextButton(enabled = !busy && !reading, onClick = {
                        if (!reading) { reading = true; scope.launch { reload() } }
                    }) { Text("重试") }
                }
            } else {
                if (hasLabels || query.isNotEmpty()) item {
                    OutlinedTextField(query, { query = it.take(64) }, label = { Text("按标签查找") }, singleLine = true,
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, localizedContentDescription("清除"))
                        } }, modifier = Modifier.fillMaxWidth())
                }
                if (result.truncated || result.skipped > 0) item { Text("部分节点未比较") }
                if (result.groups.isEmpty()) item { Text("未找到跨订阅相同节点") }
                if (groups == null) item { Text("正在读取") }
                else if (groups.isEmpty() && term.isNotEmpty() && result.groups.isNotEmpty())
                    item { Text("没有匹配的标签") }
                items(groups.orEmpty(), contentType = { "exact-group" }) { origins ->
                    Column {
                        val tags = remember(origins) { origins.mapNotNull { it.identity?.label }.distinct().sorted() }
                        TextButton(enabled = !reading && !busy, onClick = { details = origins }) {
                            Text("${origins.first().nodeLabel} × ${origins.size}", translate = false)
                        }
                        if (tags.isNotEmpty()) Text(tags.joinToString(" · "), translate = false, maxLines = 4)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("关闭") } })
}

/** A separate lazy list keeps every origin reachable, including matches beyond the former eight-row cap. */
@Composable
internal fun ExactBindingPreview(
    entries: List<ExactNodeReview.Origin>, bindings: ExactNodeBindings?, close: () -> Unit, edit: () -> Unit,
) {
    WeaveDialog(onDismissRequest = close, title = {
        Text(stringResource(R.string.exact_bindings_title), translate = false)
    }, text = {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp).testTag("exact-origin-list"),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text("仅合并显示完全相同的配置；原订阅、收藏和路由不变。") }
            items(entries) { origin ->
                Column {
                    Text(origin.nodeLabel, translate = false, style = MaterialTheme.typography.titleSmall)
                    Text(origin.sourceLabel, translate = false, style = MaterialTheme.typography.bodySmall)
                    val flags = bindings?.forOrigin(origin)
                    val labels = buildList {
                        if (flags == null) add(stringResource(R.string.exact_bindings_unknown))
                        else {
                            if (flags.favorite) add(stringResource(R.string.exact_bindings_favorite))
                            if (flags.defaultExit) add(stringResource(R.string.exact_bindings_default))
                            if (flags.appExit) add(stringResource(R.string.exact_bindings_app))
                        }
                    }
                    if (labels.isNotEmpty()) Text(labels.joinToString(" · "), translate = false,
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("关闭") } }, dismissButton = {
        if (entries.all { it.identity != null }) TextButton(onClick = edit) { Text("批量编辑本地标签") }
    })
}
