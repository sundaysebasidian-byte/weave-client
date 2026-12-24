package io.weave.client.ui

import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.weave.client.domain.Subscription
import io.weave.client.transfer.QrCodeGenerator
import io.weave.client.ui.LocalWeaveLanguage
import io.weave.client.subscription.LocalSubscriptionNameLimit

internal val SUBSCRIPTION_FILE_TYPES = arrayOf(
    "text/*",
    "application/json",
    "application/yaml",
    "application/x-yaml",
    "application/octet-stream",
    "application/x-openvpn-profile",
)

/** Consume before opening: a busy import drops the tap so it cannot replay on remount. */
internal fun dispatchImportEntry(
    entry: ImportEntry?,
    running: Boolean,
    consume: (ImportEntry) -> Boolean,
    open: (ImportEntry) -> Unit,
) {
    if (entry == null || !consume(entry) || running) return
    if (entry != ImportEntry.LINK) open(entry)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportSubscriptionDialog(
    state: SubscriptionImportState,
    onDismiss: () -> Unit,
    onImport: (name: String, url: String) -> Unit,
    onImportFile: (name: String, uri: Uri) -> Unit,
    onImportQrImage: (name: String, uri: Uri) -> Unit,
    onScanQr: (name: String, value: String) -> Unit,
    draft: SubscriptionImportDraft = remember { SubscriptionImportDraft() },
    onClearError: () -> Unit = {},
    onAccount: (user: String, password: String) -> Unit = { _, _ -> },
) {
    if (state.needsAccount) {
        OpenVpnAccountDialog(onClearError, onAccount)
        return
    }
    val name = draft.name
    val url = draft.text
    val widePunctuation = remember(url) { hasWideLinkPunctuation(url) }
    fun selectInput(text: Boolean) {
        draft.cameraDenied = false
        draft.pickerUnavailable = false
        draft.textSubmission = text
        onClearError()
    }
    val context = LocalContext.current
    var showScanner by remember { mutableStateOf(false) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) showScanner = true
        else draft.cameraDenied = true
    }
    fun launchCamera() {
        selectInput(text = false)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            showScanner = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let { onImportFile(name, it) }
    }
    val qrImagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let { onImportQrImage(name, it) }
    }
    fun launchDocumentPicker(open: () -> Unit) {
        selectInput(text = false)
        try {
            open()
        } catch (_: ActivityNotFoundException) {
            draft.pickerUnavailable = true
        } catch (_: SecurityException) {
            draft.pickerUnavailable = true
        }
    }
    fun open(entry: ImportEntry) {
        when (entry) {
            ImportEntry.LINK -> Unit
            ImportEntry.SCAN -> launchCamera()
            ImportEntry.IMAGE -> launchDocumentPicker { qrImagePicker.launch(arrayOf("image/*")) }
            ImportEntry.FILE -> launchDocumentPicker { filePicker.launch(SUBSCRIPTION_FILE_TYPES) }
        }
    }
    val inputError = state.error.takeIf { draft.textSubmission }
    val actionError = when {
        draft.cameraDenied -> "需要相机权限才能扫描二维码"
        draft.pickerUnavailable -> stringResource(R.string.subscription_file_picker_unavailable)
        else -> state.error.takeUnless { draft.textSubmission }
    }
    // Only an explicit, unconsumed tile tap can open a source outside the dialog.
    val currentRunning by rememberUpdatedState(state.running)
    val startWith = draft.startWith
    LaunchedEffect(startWith) {
        dispatchImportEntry(startWith, currentRunning, draft::consume, ::open)
    }
    if (showScanner) {
        LiveQrScanner(onDismiss = { showScanner = false }, onResult = { value ->
            showScanner = false
            onScanQr(name, value)
        })
    }

    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加订阅", fontWeight = FontWeight.Bold) },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        text = {
            val scroll = rememberScrollState()
            LaunchedEffect(actionError) {
                if (actionError != null) {
                    // Wait for the warning to be measured before revealing it in a short viewport.
                    androidx.compose.runtime.withFrameNanos { }
                    scroll.scrollTo(scroll.maxValue)
                }
            }
            Column(
                modifier = Modifier.verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Keep even internal field and selection state out of the Activity's Bundle.
                CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            draft.name = LocalSubscriptionNameLimit.truncate(it)
                            if (inputError != null) onClearError()
                        },
                        label = { Text("名称（可选）") },
                        singleLine = true,
                        enabled = !state.running,
                        modifier = Modifier.fillMaxWidth().testTag("subscription-import-name"),
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = {
                            draft.text = it
                            if (inputError != null) onClearError()
                        },
                        label = { Text("订阅链接或节点文本") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        minLines = 1,
                        maxLines = 6,
                        enabled = !state.running,
                        isError = inputError != null,
                        supportingText = if (inputError == null && !widePunctuation) null else {
                            {
                                Column {
                                    if (widePunctuation) Text("链接中有全角符号，请检查冒号、斜杠等是否为半角。")
                                    if (inputError != null) Text(inputError, modifier = Modifier.testTag("subscription-input-error"))
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("subscription-import-text"),
                    )
                }
                AddMethodTiles(::open, Modifier, ImportEntry.entries - ImportEntry.LINK, enabled = !state.running)
                if (actionError != null) {
                    Text(
                        actionError,
                        modifier = Modifier
                            .testTag(if (draft.pickerUnavailable) "subscription-file-picker-unavailable" else "subscription-action-error")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        translate = !draft.pickerUnavailable,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { selectInput(text = true); onImport(name, url) },
                enabled = url.isNotBlank() && !state.running,
            ) {
                if (state.running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (state.running) "正在校验" else "导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.running) { Text("取消") }
        },
    )
}

/** Neither field may reach the Activity's saved state. */
@Composable
internal fun OpenVpnAccountDialog(onDismiss: () -> Unit, onSubmit: (user: String, password: String) -> Unit) {
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ovpn_account_title), fontWeight = FontWeight.Bold, translate = false) },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        text = {
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = user, onValueChange = { user = it.take(256) },
                        label = { Text(stringResource(R.string.ovpn_user), translate = false) },
                        singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().testTag("ovpn-user"),
                    )
                    OutlinedTextField(
                        value = password, onValueChange = { password = it.take(256) },
                        label = { Text(stringResource(R.string.ovpn_password), translate = false) },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().testTag("ovpn-password"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(user, password) },
                enabled = io.weave.client.subscription.convert.OpenVpnAccount(user, password).valid,
                modifier = Modifier.testTag("ovpn-import"),
            ) { Text(stringResource(R.string.ovpn_import), translate = false) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun LanTransferDialog(
    state: LanTransferState,
    subscriptions: List<Subscription>,
    onDismiss: () -> Unit,
    onStartExport: (Set<String>) -> Unit,
    onStopExport: () -> Unit,
    onImport: (String, String, Long) -> Unit,
    onScanQr: (String) -> Unit,
    fileDialog: (@Composable (Set<String>, () -> Unit) -> Unit)? = null,
) {
    var fileSelection by remember { mutableStateOf<Set<String>?>(null) }
    var importDraft by remember {
        mutableStateOf(LanImportDraft().acceptValidatedScan(state.pendingLinkRevision, state.pendingLink))
    }
    LaunchedEffect(state.imported) {
        if (state.imported) importDraft = LanImportDraft()
    }
    fun visibleDraft() = importDraft.acceptValidatedScan(state.pendingLinkRevision, state.pendingLink)
    var selectedIds by remember {
        mutableStateOf<Set<String>>(emptySet())
    }
    val copyLanguage = LocalWeaveLanguage.current
    val availableIds = remember(subscriptions) { subscriptions.mapTo(linkedSetOf()) { it.id } }
    LaunchedEffect(availableIds) { selectedIds = selectedIds.intersect(availableIds) }
    var scannerError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var showScanner by remember { mutableStateOf(false) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) showScanner = true
        else scannerError = "需要相机权限才能扫描二维码"
    }
    fun launchCamera() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            showScanner = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    val qrBitmap = remember(state.exportLink) {
        state.exportLink.takeIf(String::isNotEmpty)?.let { link ->
            runCatching { QrCodeGenerator.create(link).asImageBitmap() }.getOrNull()
        }
    }
    if (showScanner) {
        LiveQrScanner(onDismiss = { showScanner = false }, onResult = { value ->
            showScanner = false
            onScanQr(value)
        })
    }

    // Export and import are separate modes so only one primary action is visible at a time.
    // Switching modes never starts or stops anything: an active export keeps running until the
    // user taps 修改分享范围 / 立即失效 or closes the dialog, exactly as before.
    var mode by rememberSaveable {
        mutableStateOf(if (state.pendingLink.isNotBlank()) LanTransferMode.IMPORT else LanTransferMode.EXPORT)
    }
    LaunchedEffect(state.pendingLinkRevision) {
        if (state.pendingLink.isNotBlank()) {
            importDraft = visibleDraft()
            mode = LanTransferMode.IMPORT
        }
    }
    val exporting = state.exportLink.isNotEmpty()
    val allSelected = availableIds.isNotEmpty() && selectedIds.containsAll(availableIds)
    val fileIds = fileSelection
    if (fileIds != null && fileDialog != null) {
        fileDialog(fileIds) { fileSelection = null }
        return
    }
    val statusText = state.error ?: scannerError ?: state.message
    val statusIsError = state.error != null || scannerError != null
    val transferNotice = rememberDialogNotice()

    WeaveDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = {
            Text("订阅互传", fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.headlineSmall.copy(
                    lineBreak = androidx.compose.ui.text.style.LineBreak.Heading,
                ))
        },
        text = {
            DialogNoticeHost(transferNotice) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .testTag("lan-transfer-list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "mode", contentType = "lan-transfer-mode") {
                        WeaveSegmentedTabs(
                            options = listOf("导出", "导入"),
                            selectedIndex = mode.ordinal,
                            onSelect = { mode = LanTransferMode.entries[it] },
                            enabled = !state.running,
                            testTags = listOf("lan-transfer-tab-export", "lan-transfer-tab-import"),
                        )
                    }
                    if (mode == LanTransferMode.EXPORT && !exporting) {
                        item(key = "export-heading", contentType = "lan-transfer-heading") {
                            AdaptiveHeadingAction(
                                heading = { headingModifier ->
                                    Column(modifier = headingModifier) {
                                        Text("导出到另一台设备", fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "只分享勾选的订阅，未勾选的不会包含在二维码或链接中。",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                        )
                                    }
                                },
                                action = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        WeaveCountBadge(
                                            "已选 ${selectedIds.size}/${subscriptions.size}",
                                            active = selectedIds.isNotEmpty(),
                                            modifier = Modifier.testTag("lan-transfer-selected-count"),
                                        )
                                        TextButton(
                                            onClick = { selectedIds = if (allSelected) emptySet() else availableIds },
                                            enabled = !state.running && availableIds.isNotEmpty(),
                                        ) { Text(if (allSelected) "全不选" else "全选") }
                                    }
                                },
                            )
                        }
                        if (subscriptions.isEmpty()) {
                            item(key = "export-empty", contentType = "lan-transfer-empty") {
                                WeaveStateBlock(title = "还没有订阅", icon = WeaveIcons.Servers)
                            }
                        }
                        items(
                            items = subscriptions,
                            key = { it.id },
                            contentType = { "lan-transfer-subscription" },
                        ) { subscription ->
                            val checked = subscription.id in selectedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = WeaveUiTokens.minTouchTarget)
                                    .weaveSelectionSurface(false)
                                    .toggleable(
                                        value = checked,
                                        enabled = !state.running,
                                        role = Role.Checkbox,
                                        onValueChange = { value ->
                                            selectedIds = if (value) selectedIds + subscription.id else selectedIds - subscription.id
                                        },
                                    )
                                    .padding(end = 10.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !state.running,
                                    onCheckedChange = null,
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        subscription.name,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        translate = false,
                                    )
                                    Text(
                                        "${subscription.nodeCount} 个节点",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                        item(key = "export-action", contentType = "lan-transfer-action") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(
                                    onClick = { onStartExport(selectedIds) },
                                    enabled = selectedIds.isNotEmpty() && !state.running,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = WeaveUiTokens.minTouchTarget)
                                        .testTag("lan-transfer-export"),
                                ) {
                                    Icon(Icons.Rounded.QrCode, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("导出所选 ${selectedIds.size} 个订阅")
                                }
                                Text(
                                    "选择要同步的订阅；同一订阅会先经过安全审计，再原位更新，不会重复堆叠副本。",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 16.sp,
                                )
                            }
                        }
                    }
                    if (mode == LanTransferMode.EXPORT && exporting) {
                        item(key = "export-active", contentType = "lan-transfer-active") {
                            LanExportActiveSection(
                                state = state,
                                qrBitmap = qrBitmap,
                                onCopy = {
                                    if (!copySensitiveText(context, "Weave 一次性局域网链接", state.exportLink)) {
                                        transferNotice.show(localizeWeaveText("无法写入剪贴板，请重试", copyLanguage))
                                    }
                                },
                                onStopExport = onStopExport,
                            )
                        }
                    }
                    if (mode == LanTransferMode.IMPORT) {
                        val draft = visibleDraft()
                        val effectiveImportLink = draft.link
                        // The sender's code must be typed out-of-band. Never reuse this device's own
                        // export code, even while this device is still sharing in the other tab.
                        val effectiveConfirmationCode = draft.confirmationCode
                        item(key = "import-heading", contentType = "lan-transfer-heading") {
                            Text("从另一台设备导入", fontWeight = FontWeight.SemiBold)
                        }
                        item(key = "import-link", contentType = "lan-transfer-field") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = effectiveImportLink,
                                    onValueChange = { importDraft = visibleDraft().editLink(it) },
                                    label = { Text("weave://lan/…") },
                                    singleLine = true,
                                    enabled = !state.running,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    ),
                                    modifier = Modifier.fillMaxWidth().testTag("lan-transfer-link"),
                                )
                                androidx.compose.material3.OutlinedButton(
                                    onClick = {
                                        scannerError = null
                                        launchCamera()
                                    },
                                    enabled = !state.running,
                                    modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget),
                                ) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("扫描二维码")
                                }
                            }
                        }
                        if (state.pendingLink.isNotBlank() && effectiveImportLink == state.pendingLink) {
                            item(key = "import-pending", contentType = "lan-transfer-notice") {
                                WeaveNotice(
                                    icon = Icons.Rounded.QrCodeScanner,
                                    message = "二维码已读入，请核对短码后再次点击导入",
                                    tone = WeaveStatusTone.PROGRESS,
                                )
                            }
                        }
                        item(key = "import-code", contentType = "lan-transfer-field") {
                            OutlinedTextField(
                                value = effectiveConfirmationCode,
                                onValueChange = { importDraft = visibleDraft().editCode(it) },
                                label = {
                                    Text("确认短码", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("lan-transfer-code-label"))
                                },
                                singleLine = true,
                                enabled = !state.running,
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword,
                                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                                ),
                                textStyle = MaterialTheme.typography.titleMedium.merge(TabularNumbers).copy(letterSpacing = 3.sp),
                                supportingText = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("发送设备显示的 6 位确认短码", style = MaterialTheme.typography.bodySmall, lineHeight = 16.sp,
                                            modifier = Modifier.testTag("lan-transfer-code-guidance"))
                                        Text("${effectiveConfirmationCode.length}/6", translate = false)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().testTag("lan-transfer-code-input"),
                            )
                        }
                        item(key = "import-action", contentType = "lan-transfer-action") {
                            Button(
                                onClick = {
                                    val current = visibleDraft()
                                    if (current.canImport && !state.running) {
                                        onImport(current.link, current.confirmationCode, current.lastScanRevision)
                                    }
                                },
                                enabled = draft.canImport && !state.running,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = WeaveUiTokens.minTouchTarget)
                                    .testTag("lan-transfer-import"),
                            ) {
                                Text("从链接导入")
                            }
                        }
                    }
                    if (fileDialog != null && !exporting) {
                        item(key = "subscription-file") {
                            val sending = mode == LanTransferMode.EXPORT
                            OutlinedButton(
                                onClick = { fileSelection = if (sending) selectedIds.toSet() else emptySet() },
                                enabled = !state.running && (!sending || selectedIds.isNotEmpty()),
                                modifier = Modifier.fillMaxWidth().testTag("subscription-file"),
                            ) { Text(if (sending) "保存为加密订阅文件" else "从加密订阅文件导入") }
                        }
                    }
                    statusText?.let { status ->
                        item(key = "status", contentType = "lan-transfer-notice") {
                            WeaveNotice(
                                icon = if (statusIsError) Icons.Rounded.Warning else WeaveIcons.Info,
                                message = status,
                                tone = if (statusIsError) WeaveStatusTone.CRITICAL else WeaveStatusTone.NEUTRAL,
                            )
                        }
                    }
                    if (state.running) {
                        item(key = "running", contentType = "lan-transfer-progress") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        }
                    }
                    item(key = "security-note", contentType = "lan-transfer-note") {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                WeaveIcons.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp).size(14.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "二维码和链接只传输端到端加密密文；成功导入一次或 5 分钟后自动失效。",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !state.running) {
                Text("关闭")
            }
        },
    )
}

private enum class LanTransferMode { EXPORT, IMPORT }

/**
 * The live one-time share: QR on a white quiet zone for scanners, the confirmation code in
 * grouped tabular digits, and the link in monospace. Copy is the single filled action; both
 * existing stop paths keep calling [onStopExport].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanExportActiveSection(
    state: LanTransferState,
    qrBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    onCopy: () -> Unit,
    onStopExport: () -> Unit,
) {
    WeaveToolSection(title = "本次分享的订阅") {
        WeaveStatusPill(text = "分享中", tone = WeaveStatusTone.PROGRESS)
        if (state.sharedNames.isNotEmpty()) {
            Text(
                state.sharedNames.joinToString(" · "),
                translate = false,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        qrBitmap?.let { bitmap ->
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Image(
                    bitmap = bitmap,
                    contentDescription = localizedContentDescription("一次性传输二维码"),
                    modifier = Modifier
                        .widthIn(max = 240.dp)
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .padding(8.dp),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(weaveToneContainer(WeaveStatusTone.POSITIVE))
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text("确认短码", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Text(
                state.confirmationCode.let { code -> if (code.length == 6) code.chunked(3).joinToString(" ") else code },
                fontSize = 26.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 2.sp,
                style = MaterialTheme.typography.headlineSmall.merge(TabularNumbers),
                translate = false,
                modifier = Modifier.testTag("lan-transfer-code"),
            )
        }
        Text(
            state.exportLink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            translate = false,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Button(onClick = onCopy, modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget)) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("复制链接")
            }
            TextButton(onClick = onStopExport, modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget)) {
                Text("修改分享范围")
            }
            TextButton(onClick = onStopExport, modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget)) {
                Text("立即失效", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Marks text as sensitive and optionally expires copies such as one-time transfer keys. */
internal fun copySensitiveText(
    context: Context,
    label: String,
    value: String,
    expireAfterCopy: Boolean = true,
): Boolean {
    val clipboard: ClipboardManager
    val copy = SensitiveClipboardCopy()
    try {
        clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = ClipData.newPlainText(label, value).apply {
            description.extras = PersistableBundle().apply {
                // Compatibility literal is consumed by Android 13+ and many older OEM clipboard UIs.
                putBoolean("android.content.extra.IS_SENSITIVE", true)
                putString(SensitiveClipboardCopy.EXTRA_COPY_TOKEN, copy.token())
            }
        }
        clipboard.setPrimaryClip(clip)
    } catch (_: SecurityException) {
        return false
    }
    fun ownsCurrentClip(): Boolean = copy.owns(
        clipboard.primaryClipDescription?.extras?.getString(SensitiveClipboardCopy.EXTRA_COPY_TOKEN),
    )

    // Android can deny the write without throwing. Confirm only our metadata, never clipboard text.
    val confirmed = try {
        ownsCurrentClip()
    } catch (_: SecurityException) {
        false
    }
    if (!expireAfterCopy) return confirmed

    // Even an unverifiable write might have succeeded. Retry ownership at expiry; no other clip
    // is eligible to be cleared. Android offers only separate, best-effort check and clear calls.
    Handler(Looper.getMainLooper()).postDelayed({
        runCatching {
            if (ownsCurrentClip()) {
                if (Build.VERSION.SDK_INT >= 28) {
                    clipboard.clearPrimaryClip()
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
    }, SENSITIVE_CLIPBOARD_TTL_MS)
    return confirmed
}

private const val SENSITIVE_CLIPBOARD_TTL_MS = 60_000L
