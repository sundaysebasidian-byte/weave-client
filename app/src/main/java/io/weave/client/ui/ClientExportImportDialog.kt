package io.weave.client.ui

import android.net.Uri
import android.Manifest
import android.content.pm.PackageManager
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.apps.InstalledApp
import io.weave.client.subscription.LocalSubscriptionNameLimit
import io.weave.client.subscription.ClientSourceCapabilities
import io.weave.client.subscription.ClientSourceCatalogue
import io.weave.client.subscription.MigrationPreview
import io.weave.client.domain.Subscription
import androidx.core.content.ContextCompat
import io.weave.client.R

/** Matches the catalogue session's limit; the backend rejects larger selections as well. */
private const val MAX_SOURCE_SELECTION = 20

/**
 * Client migration without reading another app's sandbox:
 * - Copy or share a subscription from its source; file access is limited to one user-selected export.
 * - Karing: only from an official backup the user picks, and only when the root has verified it.
 * - x2ray and anything else: explained honestly, with the manual file/text/QR fallback.
 * Every listed name, count and protocol comes from [ClientImportState]; nothing is invented here.
 */
@Composable
internal fun ClientExportImportDialog(
    clients: List<InstalledApp>, state: ClientImportState,
    onRescan: () -> Unit, onDismiss: () -> Unit,
    onPreviewFile: (String, Uri) -> Unit, onPreviewText: (String, String) -> Unit,
    onConfirm: (String) -> Unit, onReset: () -> Unit,
    onPreviewQrImage: (String, Uri) -> Unit, onOpenSubscription: (String) -> Unit,
    onListKaringSubscriptions: (Uri) -> Unit = {},
    onPreviewSourceSelection: (String, Set<String>) -> Unit = { _, _ -> },
    onConfirmSourceSelection: (String) -> Unit = {},
    karingBackupSupported: Boolean = false,
    onQuickImportText: (String) -> Unit = { onPreviewText("", it) },
    clientScanStatus: InstalledAppsStatus = InstalledAppsStatus.READY,
) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var text by rememberToolDraft { mutableStateOf("") }
    var selectedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var launcherError by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var scannerError by remember { mutableStateOf<String?>(null) }
    val pickerUnavailable = stringResource(R.string.subscription_file_picker_unavailable)
    // The manual fallback is secondary when a client is visible, but open by default otherwise.
    var manualExpanded by rememberSaveable { mutableStateOf(clients.isEmpty()) }
    var clipboardError by remember { mutableStateOf(false) }
    val catalogue = state.catalogue
    // Selection belongs to one catalogue token; a new listing starts empty.
    var selection by rememberToolDraft(catalogue?.token) { mutableStateOf(emptySet<String>()) }
    val confirmedClients = clients.takeIf { clientScanStatus == InstalledAppsStatus.READY }.orEmpty()
    val selected = confirmedClients.firstOrNull { it.packageName == selectedPackage }
    val karingInstalled = remember(clients) { clients.any { ClientSourceCapabilities.isKaring(it.packageName) } }
    val busy = state.running
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPreviewFile(name, uri)
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPreviewQrImage(name, uri)
    }
    val karingPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onListKaringSubscriptions(uri)
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) showScanner = true else scannerError = "未获得相机权限，可选择二维码图片"
    }
    if (showScanner) {
        LiveQrScanner(onDismiss = { showScanner = false }, onResult = { value ->
            showScanner = false
            text = value
            onPreviewText(name, value)
        })
    }
    val batchCompleted = state.completedSubscriptions.isNotEmpty()
    WeaveFormSheet(locked = busy, 
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("从客户端导入订阅", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("client-source-list-scroll"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    batchCompleted -> BatchCompleted(state.completedSubscriptions, busy, onOpenSubscription)
                    state.completed != null -> {
                        Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                        Text("节点已导入", style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("client-import-complete"))
                        Text(subscriptionDisplayName(state.completed.name), translate = false)
                        Text("${state.completed.nodeCount} 个节点")
                        Text("订阅已加密保存，可在订阅详情中核对并选择出口。")
                    }
                    state.batchPreview != null -> BatchPreview(
                        entries = state.batchPreview.entries,
                        sourceName = catalogue?.sourceName,
                        busy = busy,
                        onReset = onReset,
                    )
                    catalogue != null -> CatalogueSelection(
                        catalogue = catalogue,
                        selection = selection,
                        busy = busy,
                        onSelectionChange = { selection = it },
                        onReset = onReset,
                    )
                    state.preview != null -> {
                        val preview = state.preview
                        Text("解析预览", style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("client-import-preview"))
                        PreviewSummary(preview)
                        Text("此时尚未保存。确认后仅导入节点，原客户端的分流、DNS 和策略组不会迁移。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.import_connect_check),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = onReset, enabled = !busy,
                            modifier = Modifier.testTag("client-import-edit")) { Text("重新选择内容") }
                    }
                    else -> {
                        Text(stringResource(R.string.migration_paste_description), translate = false,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = {
                            val clip = runCatching {
                                context.getSystemService(ClipboardManager::class.java)?.primaryClip
                            }.getOrNull()
                            // Read text only; a content URI does not grant access to the source app.
                            val pasted = clip?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.text
                            clipboardError = pasted == null || pasted.isBlank()
                            if (!clipboardError && pasted != null) onQuickImportText(pasted.toString())
                        }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("client-import-clipboard")) {
                            Text(stringResource(R.string.migration_paste), translate = false)
                        }
                        if (clipboardError) Text(stringResource(R.string.migration_empty_clipboard),
                            translate = false, color = MaterialTheme.colorScheme.error)
                        KaringSourceCard(
                            installed = clientScanStatus.detectionResult(karingInstalled),
                            supported = karingBackupSupported,
                            busy = busy,
                            onChooseBackup = {
                                karingPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                            },
                        )
                        X2raySourceCard()
                        when (clientScanStatus) {
                            InstalledAppsStatus.IDLE, InstalledAppsStatus.LOADING ->
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            InstalledAppsStatus.FAILED ->
                                Text("无法读取应用列表", color = MaterialTheme.colorScheme.error)
                            InstalledAppsStatus.READY -> Unit
                        }
                        TextButton(onClick = onRescan, enabled = !busy) { Text("重新检测客户端") }
                        TextButton(
                            onClick = { manualExpanded = !manualExpanded },
                            modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget),
                        ) {
                            Text("其他导入方式", modifier = Modifier.weight(1f))
                            Icon(
                                if (manualExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = localizedContentDescription(if (manualExpanded) "收起" else "展开"),
                            )
                        }
                        if (manualExpanded) {
                            Text("可用格式：Clash YAML、sing-box JSON、V2Ray JSON、节点 URI 与 Base64。完整应用备份、数据库和策略包不适用于此入口。",
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            if (confirmedClients.isNotEmpty()) {
                                Text("可见来源客户端", style = MaterialTheme.typography.labelLarge)
                                confirmedClients.forEach { client ->
                                    // Selecting only chooses which client to open for its own export.
                                    WeaveChoiceRow(
                                        title = client.label,
                                        selected = selectedPackage == client.packageName,
                                        onClick = { selectedPackage = client.packageName; launcherError = false },
                                        enabled = !busy,
                                        translateTitle = false,
                                    )
                                }
                                selected?.let { client ->
                                    val uriPreferred = client.packageName in setOf("com.v2ray.ang", "moe.nb4a", "io.nekohasekai.sagernet")
                                    Text(if (uriPreferred) "建议分享节点链接或导出 URI 文本；不要选择客户端数据库备份。"
                                        else "建议导出兼容配置或复制 HTTPS 订阅链接；Weave 会按内容自动识别格式。")
                                    TextButton(onClick = {
                                        val intent = context.packageManager.getLaunchIntentForPackage(client.packageName)
                                        launcherError = intent == null || runCatching { context.startActivity(intent) }.isFailure
                                    }, enabled = !busy) { Text("打开所选客户端") }
                                }
                            } else if (clientScanStatus == InstalledAppsStatus.READY) {
                                Text("未检测到可见客户端，仍可直接导入文件、链接或二维码。")
                            }
                            if (launcherError) Text("无法打开此客户端，请自行打开后导出或分享。", color = MaterialTheme.colorScheme.error)
                            OutlinedTextField(value = name, onValueChange = { name = LocalSubscriptionNameLimit.truncate(it) },
                                label = { Text("名称（可选）") }, singleLine = true,
                                enabled = !busy, modifier = Modifier.fillMaxWidth())
                            PrivateInput {
                                OutlinedTextField(value = text, onValueChange = { text = it },
                                    label = { Text("订阅链接或节点文本") }, minLines = 2, maxLines = 6,
                                    enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("client-import-input"))
                            }
                            TextButton(onClick = { onPreviewText(name, text) }, enabled = !busy && text.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().testTag("client-import-preview-text")) { Text("解析粘贴内容") }
                            TextButton(onClick = { filePicker.launch(arrayOf("text/*", "application/json", "application/yaml", "application/x-yaml", "application/octet-stream")) },
                                enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("client-import-select-file")) { Text("选择已导出的文件") }
                            TextButton(onClick = {
                                scannerError = null
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) showScanner = true
                                else cameraPermission.launch(Manifest.permission.CAMERA)
                            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("扫描二维码") }
                            val pickerUnavailable = stringResource(io.weave.client.R.string.subscription_file_picker_unavailable)
                            TextButton(onClick = {
                                try {
                                    scannerError = null
                                    imagePicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    scannerError = pickerUnavailable
                                } catch (_: SecurityException) {
                                    scannerError = pickerUnavailable
                                }
                            }, enabled = !busy,
                                modifier = Modifier.fillMaxWidth()) { Text("识别图片") }
                            scannerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WeaveBusy(Modifier.size(24.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("正在校验")
                    }
                }
                state.error?.let {
                    WeaveNotice(
                        icon = Icons.Rounded.Warning,
                        message = it,
                        tone = WeaveStatusTone.CRITICAL,
                        modifier = Modifier.testTag("client-import-error"),
                    )
                }
            }
        },
        confirmButton = {
            val batchPreview = state.batchPreview
            when {
                batchCompleted -> Button(onClick = onReset, enabled = !busy) { Text("重新选择来源") }
                state.preview != null && batchPreview == null && catalogue == null -> {
                    val preview = state.preview
                    Button(onClick = { onConfirm(preview.token) }, enabled = !busy,
                        modifier = Modifier.testTag("client-import-confirm")) { Text("确认导入节点") }
                }
                state.completed != null -> {
                    val subscription = state.completed
                    Button(onClick = { onOpenSubscription(subscription.id) }) { Text("查看订阅") }
                }
                batchPreview != null -> Button(
                    onClick = { onConfirmSourceSelection(batchPreview.token) },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget).testTag("client-source-batch-confirm"),
                ) { Text("确认导入 ${batchPreview.entries.size} 个订阅", textAlign = TextAlign.Center) }
                catalogue != null -> {
                    // Only ids that are still listed and available are sent, never more than 20.
                    val ids = catalogue.entries.filter { it.available && it.id in selection }.map { it.id }.toSet()
                    Button(
                        onClick = { onPreviewSourceSelection(catalogue.token, ids) },
                        enabled = !busy && ids.isNotEmpty() && ids.size <= MAX_SOURCE_SELECTION,
                        modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget).testTag("client-source-preview"),
                    ) { Text("预览所选 ${ids.size} 个订阅", textAlign = TextAlign.Center) }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(if (state.completed != null || batchCompleted) "关闭" else "取消")
            }
        },
    )
}

/** Format, node count and protocols of one real preview. */
@Composable
private fun PreviewSummary(preview: MigrationPreview, modifier: Modifier = Modifier) {
    WeaveToolSection(modifier = modifier) {
        Text(subscriptionDisplayName(preview.name), fontWeight = FontWeight.SemiBold, translate = false)
        if (!preview.remote) {
            WeaveStateTag("本地快照", MaterialTheme.colorScheme.tertiary)
        }
        WeaveMetricGrid(
            metrics = listOf(
                WeaveMetric("格式", preview.format.name.replace('_', ' ')),
                WeaveMetric("节点", "${preview.counts.imported}"),
            ),
            columns = 2,
        )
        if (preview.protocols.isNotEmpty()) {
            Text(preview.protocols.sorted().joinToString(" · "), translate = false,
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        SkippedNodesText(preview.counts)
    }
}

@Composable
private fun SourceStatus(installed: Boolean) {
    WeaveStateTag(
        if (installed) "已安装" else "未检测到",
        if (installed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SourceNote(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp)
}

@Composable
private fun KaringSourceCard(installed: Boolean?, supported: Boolean, busy: Boolean, onChooseBackup: () -> Unit) {
    WeaveToolSection(
        modifier = Modifier.testTag("client-source-karing"),
        title = "Karing",
        icon = Icons.Rounded.Archive,
        translateTitle = false,
    ) {
        installed?.let { SourceStatus(installed = it) }
        if (supported) {
            SourceNote("先在 Karing 中导出一次官方备份，再选择该备份文件，即可在 Weave 内勾选要导入的订阅。")
            OutlinedButton(
                onClick = onChooseBackup,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = WeaveUiTokens.minTouchTarget)
                    .testTag("client-source-karing-backup"),
            ) { Text("选择 Karing 备份文件", textAlign = TextAlign.Center) }
        } else {
            SourceNote(stringResource(R.string.karing_manual_hint))
        }
    }
}

@Composable
private fun X2raySourceCard() {
    // No installed-state tag: no verified package identity, so nothing is claimed either way.
    WeaveToolSection(
        modifier = Modifier.testTag("client-source-x2ray"),
        title = "x2ray",
        icon = WeaveIcons.Info,
        translateTitle = false,
    ) {
        SourceNote("x2ray 尚未确认对应应用和公开接口，当前不提供订阅列表迁移。")
    }
}

@Composable
private fun CatalogueSelection(
    catalogue: ClientSourceCatalogue,
    selection: Set<String>,
    busy: Boolean,
    onSelectionChange: (Set<String>) -> Unit,
    onReset: () -> Unit,
) {
    val available = catalogue.entries.filter { it.available }
    val selectedCount = available.count { it.id in selection }
    val limitReached = selectedCount >= MAX_SOURCE_SELECTION
    Column(
        modifier = Modifier.fillMaxWidth().testTag("client-source-catalogue"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("选择要导入的订阅", style = MaterialTheme.typography.titleMedium)
        Text("来源：${catalogue.sourceName}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        if (catalogue.entries.isEmpty()) {
            WeaveStateBlock(title = "没有找到可导入的订阅", icon = WeaveIcons.Info)
        } else {
            AdaptiveHeadingAction(
                heading = { headingModifier ->
                    WeaveCountBadge(
                        "已选 $selectedCount/${available.size}",
                        active = selectedCount > 0,
                        modifier = headingModifier.wrapContentWidth(Alignment.Start).testTag("client-source-selected-count"),
                    )
                },
                action = {
                    Row {
                        if (available.size in 1..MAX_SOURCE_SELECTION) {
                            TextButton(
                                onClick = { onSelectionChange(available.map { it.id }.toSet()) },
                                enabled = !busy && selectedCount < available.size,
                            ) { Text("全选") }
                        }
                        TextButton(onClick = { onSelectionChange(emptySet()) }, enabled = !busy && selection.isNotEmpty()) {
                            Text("全不选")
                        }
                    }
                },
            )
            Text(
                "每次最多选择 20 个订阅",
                color = if (limitReached) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
            catalogue.entries.forEach { entry ->
                val checked = entry.id in selection
                val enabled = !busy && entry.available && (checked || !limitReached)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = WeaveUiTokens.minTouchTarget)
                        .weaveSelectionSurface(checked)
                        .toggleable(
                            value = checked,
                            enabled = enabled,
                            role = Role.Checkbox,
                            onValueChange = { value -> onSelectionChange(if (value) selection + entry.id else selection - entry.id) },
                        )
                        .testTag("client-source-entry-${entry.id}")
                        .padding(end = 10.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null, enabled = enabled,
                        modifier = Modifier.padding(horizontal = 12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(subscriptionDisplayName(entry.name), fontWeight = FontWeight.SemiBold, translate = false,
                            maxLines = 3, overflow = TextOverflow.Ellipsis,
                            color = if (entry.available) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                        if (!entry.available) {
                            // The backend's own reason, never a generic success/failure guess.
                            Text(entry.reason ?: "暂不可导入", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp, lineHeight = 16.sp)
                        }
                    }
                }
            }
            Text("此时尚未保存。确认后仅导入节点，原客户端的分流、DNS 和策略组不会迁移。",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        TextButton(onClick = onReset, enabled = !busy) { Text("重新选择来源") }
    }
}

@Composable
private fun BatchPreview(
    entries: List<MigrationPreview>,
    sourceName: String?,
    busy: Boolean,
    onReset: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("client-source-batch-preview"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("将导入 ${entries.size} 个订阅", style = MaterialTheme.typography.titleMedium)
        sourceName?.let {
            Text("来源：$it", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
        entries.forEach { preview -> PreviewSummary(preview) }
        WeaveNotice(
            icon = WeaveIcons.Info,
            message = "确认后所选订阅一并加密保存；任一订阅出错时不会保存任何一个。",
            tone = WeaveStatusTone.NEUTRAL,
        )
        Text("此时尚未保存。确认后仅导入节点，原客户端的分流、DNS 和策略组不会迁移。",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        Text(stringResource(R.string.import_connect_check),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        TextButton(onClick = onReset, enabled = !busy) { Text("重新选择来源") }
    }
}

@Composable
private fun BatchCompleted(subscriptions: List<Subscription>, busy: Boolean, onOpen: (String) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("client-source-completed"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
        Text("已导入 ${subscriptions.size} 个订阅", style = MaterialTheme.typography.titleMedium)
        Text("订阅已加密保存，可在订阅详情中核对并选择出口。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        subscriptions.forEach { subscription ->
            WeaveToolSection {
                Text(subscriptionDisplayName(subscription.name), fontWeight = FontWeight.SemiBold, translate = false,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("${subscription.nodeCount} 个节点", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                OutlinedButton(
                    onClick = { onOpen(subscription.id) },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget).testTag("client-source-open-${subscription.id}"),
                ) { Text("查看订阅") }
            }
        }
        Text("导入内容为本地快照，不会自动从原订阅地址更新。",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    }
}
