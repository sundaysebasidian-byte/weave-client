package io.weave.client.ui

import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.History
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import io.weave.client.core.engine.QualityMatrixBuilder
import io.weave.client.core.engine.QualityMatrixRow
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.transfer.QrCodeGenerator
import io.weave.client.ui.LocalWeaveLanguage
import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.subscription.LocalSubscriptionNameLimit
import io.weave.client.subscription.SubscriptionAuditSeverity

private val SUBSCRIPTION_FILE_TYPES = arrayOf(
    "text/*",
    "application/json",
    "application/yaml",
    "application/x-yaml",
    "application/octet-stream",
    "application/x-openvpn-profile",
)

/** Consume before opening: a busy import drops the tap so it cannot replay on remount. */
internal fun dispatchSubscriptionSource(
    source: SubscriptionSourceKind?,
    running: Boolean,
    consume: (SubscriptionSourceKind) -> Boolean,
    openQr: () -> Unit,
    openFile: () -> Unit,
) {
    if (source == null || !consume(source) || running) return
    when (source) {
        SubscriptionSourceKind.QR_CODE -> openQr()
        SubscriptionSourceKind.LOCAL_FILE -> openFile()
        else -> Unit
    }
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
    fun chooseFile() = launchDocumentPicker { filePicker.launch(SUBSCRIPTION_FILE_TYPES) }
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
        dispatchSubscriptionSource(startWith, currentRunning, draft::consume, ::launchCamera, ::chooseFile)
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
                Text(
                    "支持 HTTPS、URI/Base64、Clash YAML、sing-box JSON、二维码和本地文件；内容仅在本机校验并用 Android Keystore 加密保存。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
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
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = ::launchCamera,
                        enabled = !state.running,
                    ) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("扫描二维码")
                    }
                    TextButton(
                        onClick = {
                            launchDocumentPicker { qrImagePicker.launch(arrayOf("image/*")) }
                        },
                        enabled = !state.running,
                    ) {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("识别图片")
                    }
                }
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
            FlowRow {
                TextButton(onClick = ::chooseFile, enabled = !state.running) {
                    Text("选择文件")
                }
                TextButton(onClick = onDismiss, enabled = !state.running) {
                    Text("取消")
                }
            }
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

@Composable
internal fun SubscriptionManagerDialog(
    subscription: Subscription,
    nodes: List<ProxyNode>,
    state: SubscriptionEditorState,
    health: SubscriptionHealthState,
    vpnConnected: Boolean,
    onCheckHealth: () -> Unit,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onReplaceRemote: (String, String) -> Unit,
    onReplaceFile: (String, Uri) -> Unit,
    affectedRouteCount: Int,
    isDefaultRoute: Boolean,
    onDelete: () -> Unit,
    onPreviewCheckpoint: ((String) -> Unit)? = null,
    onEditManualNode: (() -> Unit)? = null,
    onCopyNode: ((ProxyNode) -> Unit)? = null,
    nodesPending: Boolean = false,
) {
    val editor = state.editor
    val copy = rememberAppOwnedCopy()
    val committedName = editor?.name ?: subscription.name
    val detailListState = androidx.compose.runtime.key(subscription.id) { rememberLazyListState() }
    var editCadence by remember(subscription.id) { mutableStateOf(false) }
    var editCheckpoint by remember(subscription.id) { mutableStateOf(false) }
    var historyNode by remember(subscription.id) { mutableStateOf<ProxyNode?>(null) }
    var name by remember(subscription.id, committedName) { mutableStateOf(committedName) }
    // Renaming or refreshing details can advance the editor revision without touching the source.
    // Keep the draft only while this provider and its committed source are still the same.
    val committedUrl = editor?.sourceUrl.orEmpty()
    var sourceUrl by remember(subscription.id, editor?.sourceKind, committedUrl) { mutableStateOf(committedUrl) }
    var revealSourceUrl by remember(subscription.id, editor?.sourceKind, committedUrl) { mutableStateOf(false) }
    var nodeQuery by rememberSaveable(subscription.id) { mutableStateOf("") }
    var confirmingDelete by remember(subscription.id) { mutableStateOf(false) }
    val healthByName = remember(health.nodes) {
        NodeHealthIndex(health.nodes)
    }
    val nameHints = rememberPickerNameHints(nodes, subscription.id)
    var nodeFilter by remember(subscription.id) { mutableStateOf(NodeFilter()) }
    var comparing by remember(subscription.id) { mutableStateOf(false) }
    var selected by remember(subscription.id, nodes) { mutableStateOf(emptyList<ProxyNode>()) }
    var showComparison by remember(subscription.id, nodes) { mutableStateOf(false) }
    if (showComparison && nameHints != null) {
        CompareNodes(selected, nameHints, healthByName, health.checkedAtMillis != null, { showComparison = false }) {
            selected = selected - it
            if (selected.isEmpty()) showComparison = false
        }
    }
    val searchedNodes = rememberFilteredPickerNodes(
        rememberRankedPickerNodes(nodes, healthByName, nameHints = nameHints), nodeQuery,
    )
    val orderedNodes = exploredNodes(searchedNodes, nodeFilter, healthByName, health.checkedAtMillis != null)
    val qualityRows = remember(health.nodes) { QualityMatrixBuilder.previewRows(health.nodes) }
    // Quality previews reference names, not IDs. Only index collisions and keep long scans off Main.
    val qualityNames = if (qualityRows.isNotEmpty() && !nameHints.isNullOrEmpty()) {
        val project = remember(nodes, nameHints) {
            { checkActive: () -> Unit ->
                buildMap {
                    nodes.forEachIndexed { index, node ->
                        if (index % 128 == 0) checkActive()
                        if (node.id in nameHints) put(node.name, pickerDisplayName(node, nameHints))
                    }
                }
            }
        }
        rememberNodeProjection(nodes.size, project, project)
    } else null
    var pickerUnavailable by remember(subscription.id) { mutableStateOf(false) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let { onReplaceFile(name, it) }
    }

    if (editCadence) {
        SourceCadenceDialog(subscription.id) { editCadence = false }
        return
    }
    if (editCheckpoint && onPreviewCheckpoint != null) {
        SubscriptionCheckpointDialog(subscription.id, { editCheckpoint = false }, { generation ->
            editCheckpoint = false; onPreviewCheckpoint(generation)
        })
        return
    }
    if (confirmingDelete) {
        WeaveDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("删除订阅？", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "将永久删除「${subscription.name}」、加密订阅地址和 ${subscription.nodeCount} 个节点。",
                    )
                    if (affectedRouteCount > 0) {
                        Text(
                            "引用它的 $affectedRouteCount 条应用规则也会删除，这些应用随后使用默认出口。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                    if (isDefaultRoute) {
                        Text(
                            "默认出口将切换到其他订阅；没有其他订阅时保持断开，避免静默直连。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                    Text(
                        "此操作无法撤销。",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDelete) {
                    Text("永久删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) {
                    Text("取消")
                }
            },
        )
        return
    }

    WeaveDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        title = {
            Column {
                Text("订阅详情", fontWeight = FontWeight.Bold)
                Text(
                    "${subscription.nodeCount} 个节点 · 本地加密保存",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
        },
        text = {
            LazyColumn(
                state = detailListState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp)
                    .fadeBelow { detailListState.canScrollForward }
                    .testTag("subscription-detail-list"),
            ) {
                item(key = "details", contentType = "subscription-details") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) details@{
                        if (state.loading) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                        } else {
                            Text(
                                when {
                                    subscription.manualNode -> stringResource(R.string.net_manual)
                                    editor == null || editor.sourceKind == SubscriptionSourceKind.UNKNOWN -> copy("来源未知")
                                    else -> copy("来源：${copy(editor.sourceKind.label)}")
                                },
                                translate = false,
                                modifier = Modifier.testTag("subscription-source"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                            if (onPreviewCheckpoint != null) TextButton(onClick = { editCheckpoint = true }, enabled = !state.running, modifier = Modifier.flushStart()) {
                                Text("本地恢复点")
                            }
                            if (subscription.remote) TextButton(onClick = { editCadence = true }, enabled = !state.running, modifier = Modifier.flushStart()) {
                                Text("此订阅的更新周期")
                            }
                            editor?.importCounts?.let { counts ->
                                Text(
                                    "${copy("导入计数")} · ${copy("主文件")} ${counts.root} · ${copy("集合节点")} ${counts.providers} (${counts.collections}) · ${copy("最终导入")} ${counts.imported}",
                                    translate = false, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                SkippedNodesText(counts)
                            }
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = LocalSubscriptionNameLimit.truncate(it) },
                                label = { Text("订阅名称") },
                                singleLine = true,
                                enabled = !state.running,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextButton(
                                modifier = Modifier.flushStart(),
                                onClick = { onRename(name.trim()) },
                                enabled = !state.running && name.isNotBlank() && name.trim() != committedName.trim(),
                            ) {
                                Text("保存名称")
                            }
                            if (subscription.manualNode) {
                                onEditManualNode?.let { edit ->
                                    TextButton(onClick = edit, enabled = !state.running, modifier = Modifier.flushStart()) { Text("编辑连接参数") }
                                }
                            }
                            if (!subscription.manualNode) {
                                OutlinedTextField(
                                    value = sourceUrl,
                                    onValueChange = { sourceUrl = it.take(4096) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                                    supportingText = if (hasWideLinkPunctuation(sourceUrl)) {
                                        { Text("链接中有全角符号，请检查冒号、斜杠等是否为半角。") }
                                    } else null,
                                    label = {
                                        Text(
                                            if (editor?.sourceKind ==
                                                io.weave.client.domain.SubscriptionSourceKind.REMOTE
                                            ) {
                                                "HTTPS 订阅地址"
                                            } else {
                                                "改为 HTTPS 订阅地址（可选）"
                                            },
                                        )
                                    },
                                    singleLine = true,
                                    enabled = !state.running,
                                    visualTransformation = if (revealSourceUrl) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    trailingIcon = if (sourceUrl.isNotEmpty()) {
                                        {
                                            IconButton(
                                                onClick = { revealSourceUrl = !revealSourceUrl },
                                            ) {
                                                Icon(
                                                    if (revealSourceUrl) {
                                                        WeaveIcons.EyeOff
                                                    } else {
                                                        WeaveIcons.Eye
                                                    },
                                                    contentDescription = if (revealSourceUrl) {
                                                        localizedContentDescription("隐藏订阅地址")
                                                    } else {
                                                        localizedContentDescription("显示订阅地址")
                                                    },
                                                )
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        modifier = Modifier.flushStart(),
                                        onClick = {
                                            pickerUnavailable = false
                                            try {
                                                filePicker.launch(
                                                    arrayOf(
                                                        "text/*",
                                                        "application/json",
                                                        "application/yaml",
                                                        "application/x-yaml",
                                                        "application/octet-stream",
                                                    ),
                                                )
                                            } catch (_: ActivityNotFoundException) {
                                                pickerUnavailable = true
                                            } catch (_: SecurityException) {
                                                pickerUnavailable = true
                                            }
                                        },
                                        enabled = !state.running,
                                    ) {
                                        Text("选择文件替换")
                                    }
                                    Button(
                                        onClick = { pickerUnavailable = false; onReplaceRemote(name, sourceUrl) },
                                        enabled = !state.running && sourceUrl.isNotBlank(),
                                    ) {
                                        Text("更新远程订阅")
                                    }
                                }
                                }
                                (if (pickerUnavailable) stringResource(R.string.subscription_file_picker_unavailable) else state.error)?.let { error ->
                                    Text(
                                        error,
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 12.sp,
                                        translate = !pickerUnavailable,
                                    )
                            }
                            if (state.running) {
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
                            state.audit?.let { audit ->
                                val auditColor = when (audit.severity) {
                                    SubscriptionAuditSeverity.CLEAN -> MaterialTheme.colorScheme.secondary
                                    SubscriptionAuditSeverity.REVIEW -> MaterialTheme.colorScheme.tertiary
                                    SubscriptionAuditSeverity.BLOCKED -> MaterialTheme.colorScheme.error
                                }
                                LiquidGlassPanel(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text("订阅安全审计", color = auditColor, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text(
                                            "${audit.summary} · ${audit.oldNodeCount} → ${audit.newNodeCount} 节点",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall,
                                            lineHeight = 16.sp,
                                        )
                                        audit.findings.take(3).forEach { finding ->
                                            Text(
                                                "· ${finding.title}：${finding.detail}",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodySmall,
                                                lineHeight = 16.sp,
                                            )
                                        }
                                    }
                                }
                            }
                            WeaveDivider()
                            // Keep the rename form and its focus while the catalog is being scoped.
                            if (nodesPending) {
                                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp).testTag("subscription-nodes-loading"))
                                return@details
                            }
                            AdaptiveHeadingAction(
                                heading = { headingModifier ->
                                    Text(
                                        "节点  ${nodes.size}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        modifier = headingModifier,
                                    )
                                },
                                action = {
                                    TextButton(
                                        modifier = Modifier.flushStart(),
                                        onClick = onCheckHealth,
                                        enabled = vpnConnected && !health.running && !state.running,
                                    ) {
                                        if (health.running) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(Modifier.width(7.dp))
                                        }
                                        Text(if (health.running) "测速中" else "多次测速并排序")
                                    }
                                },
                            )
                            Text(
                                stringResource(R.string.subscription_probe_loss),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 16.sp,
                            )
                            health.error?.let {
                                Text(
                                    it,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 16.sp,
                                )
                            }
                            if (health.checkedAtMillis != null && health.nodes.isNotEmpty()) {
                                val summary = remember(health.nodes) { SubscriptionProbeSummary.fromNodes(health.nodes) }
                                val available = summary.availableNodes
                                // The same three measured values as before, as compact tiles.
                                // A missing value stays "—"; no tile is invented for DNS/TLS.
                                WeaveMetricGrid(
                                    metrics = listOf(
                                        WeaveMetric(
                                            label = copy("可用"),
                                            value = "$available/${health.nodes.size}",
                                            tone = when {
                                                available == 0 -> WeaveStatusTone.CRITICAL
                                                available < health.nodes.size -> WeaveStatusTone.CAUTION
                                                else -> WeaveStatusTone.POSITIVE
                                            },
                                        ),
                                        WeaveMetric(
                                            label = copy("中位延迟"),
                                            value = summary.medianLatencyMs?.let { "$it ms" } ?: "—",
                                        ),
                                        WeaveMetric(label = "P95", value = summary.worstP95Ms?.let { "$it ms" } ?: "—"),
                                    ),
                                )
                                Text(
                                    probeResultText(
                                        summary.attempts,
                                        summary.successes,
                                        LocalWeaveLanguage.current,
                                        staged = LocalStagedWeaveLocale.current,
                                        released = LocalReleasedAppCopy.current,
                                    ),
                                    translate = false, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (qualityRows.isNotEmpty()) {
                                Text(
                                    "质量矩阵",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                Text(
                                    stringResource(R.string.subscription_probe_blank),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 16.sp,
                                )
                                qualityRows.forEach { row ->
                                    QualityMatrixEntry(row, qualityNames?.get(row.name) ?: NodeDisplayName.core(row.name))
                                }
                            }
                            ManualScenarioPanel(subscription, nodes, health)
                            if (!vpnConnected && health.error == null) {
                                Text(
                                    "连接 VPN 后可检测当前运行配置中的节点",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (nodes.size > 1 || nodeFilter != NodeFilter() || shouldShowSubscriptionNodeSearch(nodes.size, nodeQuery)) {
                                OutlinedTextField(
                                    leadingIcon = { NodeTools(nodes, nodeFilter) { nodeFilter = it } },
                                    value = nodeQuery,
                                    onValueChange = { nodeQuery = boundedSearchInput(it, 120) },
                                    label = { Text("搜索节点或协议") },
                                    trailingIcon = {
                                        if (nodeQuery.isNotEmpty()) TextButton(onClick = { nodeQuery = "" }) {
                                            Text("清除搜索")
                                        }
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
                if (!state.loading && !nodesPending) {
                    if (orderedNodes == null || nameHints == null) {
                        item { CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp) }
                    } else if (orderedNodes.isEmpty()) {
                        item(key = "empty", contentType = "subscription-empty") {
                            Text(
                                "没有匹配的节点",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(vertical = 16.dp),
                            )
                        }
                    } else {
                        items(
                            items = orderedNodes,
                            key = { "node.${it.id}" },
                            contentType = { "subscription-node" },
                        ) { node ->
                            SubscriptionNodeRow(
                                node = node,
                                displayName = pickerDisplayName(node, nameHints),
                                health = healthByName[node.name],
                                checked = health.checkedAtMillis != null,
                                onHistory = { historyNode = node },
                                comparison = if (!comparing) null else {
                                    {
                                        val chosen = node in selected
                                        androidx.compose.material3.Checkbox(
                                            checked = chosen,
                                            enabled = chosen || selected.size < 3,
                                            onCheckedChange = {
                                                selected = if (chosen) selected - node else (selected + node).take(3)
                                            },
                                            modifier = Modifier.testTag("compare-${node.id}"),
                                        )
                                    }
                                },
                                onCopy = onCopyNode?.takeUnless { state.running }?.let { copyNode -> { copyNode(node) } },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (nodes.size > 1 && !state.loading && !nodesPending) {
                TextButton(
                    onClick = { if (comparing && selected.isNotEmpty()) showComparison = true else comparing = !comparing },
                    modifier = Modifier.testTag("node-compare"),
                ) {
                    val label = stringResource(R.string.library_compare)
                    Text(if (comparing) "$label · ${selected.size}/3" else label, translate = false)
                }
            }
            TextButton(onClick = onDismiss, enabled = !state.running) {
                Text("关闭")
            }
        },
        dismissButton = {
            TextButton(
                onClick = { confirmingDelete = true },
                enabled = !state.running && !state.loading,
            ) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.width(6.dp))
                Text("删除订阅", color = MaterialTheme.colorScheme.error)
            }
        },
    )
    historyNode?.let { node ->
        NodeProbeHistoryDialog(subscription.id, node, health.checkedAtMillis) { historyNode = null }
    }
}

@Composable
private fun SubscriptionNodeRow(
    node: ProxyNode,
    displayName: String,
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
    onHistory: () -> Unit,
    comparison: (@Composable () -> Unit)?,
    onCopy: (() -> Unit)?,
) {
    // Same structure as the route picker: full-width name, then one wrapping line with the
    // protocol and exact probe evidence. The old four-letter badge only repeated the protocol.
    // One root layout: a lazy item stacks multiple roots on top of each other.
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            comparison?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    displayName,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 19.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    translate = false,
                )
                NodeHealthEvidence(
                    protocol = node.protocol,
                    health = health,
                    checked = checked,
                )
            }
            if (onCopy != null) IconButton(onClick = onCopy) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.net_copy_node, node.name))
            }
            IconButton(onClick = onHistory, modifier = Modifier.testTag("probe-history-${node.id}")) {
                Icon(Icons.Rounded.History, contentDescription = stringResource(R.string.probe_history_node, node.name))
            }
        }
        WeaveInsetDivider()
    }
}

@Composable
private fun QualityMatrixEntry(row: QualityMatrixRow, displayName: String) {
    val copy = rememberAppOwnedCopy()
    val scoreColor = when {
        row.stabilityScore == null -> MaterialTheme.colorScheme.onSurfaceVariant
        row.stabilityScore >= 85 -> MaterialTheme.colorScheme.secondary
        row.stabilityScore >= 65 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.error
    }
    LiquidGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(13.dp),
        elevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // The stability label is a trailing node status too; it now sits under the full-width
            // name rather than competing with it for the Row.
            Text(
                displayName,
                translate = false,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The ranking score is already a 0–100 value; the bar draws exactly that value
                // and is omitted when the core produced no score.
                row.stabilityScore?.let { score ->
                    WeaveMeterBar(
                        fraction = score / 100f,
                        color = scoreColor,
                        modifier = Modifier.width(44.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    row.stabilityScore?.let { "$it · ${row.stabilityLabel}" } ?: "未完成",
                    color = scoreColor,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                )
            }
            Text(
                buildString {
                    append(row.protocol)
                    append(" · ")
                    append(copy("中位"))
                    append(" ${row.medianLatencyMs ?: "—"} ms")
                    append(" · ")
                    append(row.p95LatencyMs?.let { "P95 ${it}ms" } ?: "P95—")
                    append(" · ")
                    append(copy("抖动"))
                    append(" ")
                    append(row.jitterMs?.toString() ?: "—")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                translate = false,
            )
            Text(
                probeResultText(
                    row.totalSamples,
                    row.successfulSamples,
                    LocalWeaveLanguage.current,
                    staged = LocalStagedWeaveLocale.current,
                    released = LocalReleasedAppCopy.current,
                ),
                translate = false, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
