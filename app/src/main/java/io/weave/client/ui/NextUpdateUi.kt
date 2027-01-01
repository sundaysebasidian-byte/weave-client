package io.weave.client.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.weave.client.BuildConfig
import io.weave.client.R
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.domain.TrafficFormat
import io.weave.client.ui.update.NextApkAction
import io.weave.client.ui.update.NextUpdateController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

private const val APK_MIME = "application/vnd.android.package-archive"

@Composable
internal fun NextUpdateUi(
    controller: NextUpdateController,
    visible: Boolean,
    canShowNotice: Boolean,
    snackbar: SnackbarHostState,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val language = LocalWeaveLanguage.current
    val latestPackaged by rememberUpdatedState(LocalReleasedAppCopy.current)
    val notice = controller.notice
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val showNotice = canShowNotice && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    // A foreground check never interrupts navigation or takes the user to an installer.
    LaunchedEffect(notice, showNotice, language, snackbar) {
        if (notice != null && showNotice) {
            val result = snackbar.showSnackbar(
                message = resolveAppOwnedCopy("发现可用的应用更新", language, staged = null, released = latestPackaged) + " · " + notice.version,
                actionLabel = resolveAppOwnedCopy("查看更新", language, staged = null, released = latestPackaged),
                withDismissAction = true,
            )
            controller.dismissNotice(notice)
            if (result == SnackbarResult.ActionPerformed) onOpen()
        }
    }
    LaunchedEffect(visible, notice) {
        if (visible && notice != null) controller.dismissNotice(notice)
    }

    // Registered unconditionally so a recreated Activity can still receive the picker result.
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var pickerError by rememberSaveable { mutableStateOf(false) }
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(APK_MIME)) { uri ->
        pickerOpen = false
        if (uri != null) controller.save(uri)
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val installResult by io.weave.client.ui.update.NextInstallResults.events.collectAsState()
    LaunchedEffect(installResult, controller.installSessionId) { installResult?.let(controller::installResult) }
    val pendingConfirm = controller.pendingConfirm
    LaunchedEffect(pendingConfirm, lifecycleState) {
        if (pendingConfirm != null && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            val (sessionId, confirmIntent) = pendingConfirm
            val launchIntent = android.content.Intent(confirmIntent).apply {
                if (context !is android.app.Activity) addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            var launched = false
            try {
                val permit = WeaveVpnService.pauseForUpdate(context, sessionId)
                // Suspension may have moved the Activity or replaced the current installation.
                if (permit != null && WeaveVpnService.canLaunchInstaller(context, sessionId, permit) &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    controller.installSessionId == sessionId && controller.pendingConfirm?.first == sessionId
                ) {
                    context.startActivity(launchIntent)
                    launched = true
                }
                controller.consumePendingConfirm(sessionId, launched)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                controller.consumePendingConfirm(sessionId, launched = false)
            } finally {
                // Leaving RESUMED after a successful launch belongs to the installer. Before a
                // launch (including coroutine cancellation), only retire this exact handoff.
                if (!launched) withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { WeaveVpnService.resumeAfterFailedUpdate(context.applicationContext, sessionId) }
                }
            }
        }
    }
    // A recreated Activity may receive the permission result while the dialog is closed.
    var permissionOpen by rememberSaveable { mutableStateOf(false) }
    val allowInstalls = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (permissionOpen) {
            permissionOpen = false
            if (controller.staged && context.packageManager.canRequestPackageInstalls()) controller.install()
            else controller.installPermissionNeeded()
        }
    }

    val release = controller.release
    fun install() {
        pickerError = false
        if (context.packageManager.canRequestPackageInstalls()) {
            controller.install()
            return
        }
        controller.installPermissionNeeded()
        try {
            permissionOpen = true
            allowInstalls.launch(
                android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}"),
                ),
            )
        } catch (_: ActivityNotFoundException) {
            permissionOpen = false
        } catch (_: SecurityException) {
            permissionOpen = false
        }
    }
    // A manual choice, not automatic checking, sets verifiedAction. Defer UI launches while
    // backgrounded; the controller consumes the choice once even across Activity recreation.
    LaunchedEffect(controller, controller.verifiedAction, controller.busy, lifecycleState, visible, pickerOpen, permissionOpen) {
        if (!visible || !lifecycleState.isAtLeast(Lifecycle.State.RESUMED) || pickerOpen || permissionOpen)
            return@LaunchedEffect
        when (controller.takeVerifiedAction()) {
            NextApkAction.INSTALL -> install()
            NextApkAction.SAVE -> if (release != null) {
                pickerOpen = true
                try {
                    saveDocument.launch(release.name)
                } catch (_: ActivityNotFoundException) {
                    pickerOpen = false
                    pickerError = true
                } catch (_: SecurityException) {
                    pickerOpen = false
                    pickerError = true
                }
            }
            null -> Unit
        }
    }

    if (!visible) return
    val blocked = controller.busy || controller.verifiedAction != null || pickerOpen ||
        permissionOpen || controller.installSessionId != null
    val downloadProgress by controller.downloadProgress.collectAsState()
    fun dismiss() {
        if (!blocked) {
            if (controller.staged) controller.discard()
            pickerError = false
            onDismiss()
        }
    }

    val screen = updateScreen(controller.status, pickerError && controller.staged, controller.ready)
    val percent = downloadProgress.coerceIn(0, 100)
    val version = release?.version ?: BuildConfig.VERSION_NAME
    val title = when (screen) {
        UpdateScreen.AVAILABLE -> version
        UpdateScreen.DOWNLOADING -> "$percent%"
        UpdateScreen.IDLE -> localizedContentDescription("应用更新")
        UpdateScreen.INELIGIBLE -> localizedContentDescription("当前版本或设备不支持从 GitHub 更新。")
        else -> stringResource(requireNotNull(screen.title))
    }
    val detail = when {
        screen == UpdateScreen.CURRENT ->
            stringResource(R.string.app_update_build, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toString())
        screen == UpdateScreen.AVAILABLE && release != null ->
            stringResource(R.string.app_update_size, BuildConfig.VERSION_NAME, TrafficFormat.bytes(release.size).replace(".0 ", " "))
        release != null && screen != UpdateScreen.CHECKING -> version
        else -> stringResource(R.string.app_update_local, BuildConfig.VERSION_NAME)
    }
    val actions = screen.actions(release != null, controller.staged)
    val showCheck = actions.firstOrNull() != UpdateAction.CHECK && UpdateAction.CHECK in actions
    fun perform(action: UpdateAction) {
        pickerError = false
        when (action) {
            UpdateAction.CHECK, UpdateAction.RETRY -> controller.manual()
            UpdateAction.CANCEL -> controller.cancelCheckOrDownload()
            UpdateAction.CLOSE -> dismiss()
            UpdateAction.INSTALL, UpdateAction.DOWNLOAD -> controller.prepare(NextApkAction.INSTALL)
            UpdateAction.SAVE -> controller.prepare(NextApkAction.SAVE)
        }
    }

    // The painting and the grip share the scrolling header, including on short landscape screens.
    SheetFrame(::dismiss, Modifier.testTag("app-update-dialog"), SecureFlagPolicy.Inherit, locked = blocked, showGrip = false) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxHeight < 410.dp
            val scheme = MaterialTheme.colorScheme
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = if (compact) 4.dp else 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                UpdateHeader(
                    screen.stroke, percent, blocked, compact, showCheck,
                    onCheck = { perform(UpdateAction.CHECK) }, onDismiss = ::dismiss,
                )
                val number = screen == UpdateScreen.DOWNLOADING || screen == UpdateScreen.AVAILABLE
                val titleSize = when {
                    number -> 40
                    title.length > 22 -> 22
                    else -> 30
                }
                androidx.compose.material3.Text(
                    title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium,
                    fontSize = titleSize.sp, lineHeight = (if (titleSize == 22) 28 else 46).sp,
                    textAlign = TextAlign.Center,
                    style = if (number) TextStyle(textDirection = TextDirection.Ltr) else MaterialTheme.typography.titleLarge,
                    autoSize = if (number) TextAutoSize.StepBased(18.sp, titleSize.sp, 1.sp) else null,
                    maxLines = if (number) 1 else Int.MAX_VALUE,
                    color = if (screen == UpdateScreen.VERIFY_FAILED) scheme.error else scheme.onSurface,
                    modifier = Modifier.padding(horizontal = 24.dp).testTag("app-update-status")
                        .semantics { heading(); liveRegion = LiveRegionMode.Polite },
                )
                Text(
                    detail, translate = false, fontSize = 13.sp, lineHeight = 20.sp,
                    color = if (LocalMonetPainting.current != null) scheme.onSurface else scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp).testTag("app-update-detail"),
                )
                if (actions.isNotEmpty()) {
                    UpdateButtons(actions, compact, blocked || !controller.ready, controller.canCancel, ::perform)
                }
                if (controller.ready && controller.eligible) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = if (compact) 4.dp else 10.dp)
                            .heightIn(min = WeaveUiTokens.rowMinHeight).testTag("app-update-automatic")
                            .toggleable(controller.enabled, role = Role.Switch, onValueChange = controller::changeAutomatic),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("自动检查更新", fontWeight = FontWeight.Medium, fontSize = 15.sp,
                            modifier = Modifier.weight(1f).padding(end = 12.dp))
                        WeaveSwitch(checked = controller.enabled, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateHeader(
    stroke: UpdateStroke,
    percent: Int,
    blocked: Boolean,
    compact: Boolean,
    showCheck: Boolean,
    onCheck: () -> Unit,
    onDismiss: () -> Unit,
) {
    val art = LocalMonetPainting.current.takeUnless { stroke == UpdateStroke.BROKEN }
    val scheme = MaterialTheme.colorScheme
    val height = if (compact) 88.dp else 150.dp
    val dismissible = if (blocked) Modifier else Modifier.semantics {
        dismiss {
            onDismiss()
            true
        }
    }
    Box(Modifier.fillMaxWidth().then(dismissible)) {
        if (art != null) {
            MonetSheetHeader(art, Modifier.fillMaxWidth().height(height + if (compact) 54.dp else 86.dp))
        }
        SheetGrip(art?.ink ?: scheme.outline)
        UpdateStrand(
            stroke, percent, blocked, art?.ink,
            Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                .padding(top = 30.dp, bottom = if (compact) 4.dp else 14.dp).height(height),
        )
        if (showCheck) {
            IconButton(
                onClick = onCheck, enabled = !blocked,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 12.dp)
                    .size(WeaveUiTokens.minTouchTarget).testTag(UpdateAction.CHECK.tag),
            ) {
                val backing = if (art == null) Modifier else Modifier.background(scheme.surface, CircleShape).padding(6.dp)
                Icon(
                    Icons.Rounded.Refresh, localizedContentDescription(UpdateAction.CHECK.label),
                    modifier = backing, tint = scheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun UpdateButtons(
    actions: List<UpdateAction>,
    compact: Boolean,
    blocked: Boolean,
    canCancel: Boolean,
    perform: (UpdateAction) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val darkArt = LocalMonetPainting.current != null && isGraphite()
    val quiet = ButtonDefaults.buttonColors(containerColor = scheme.surfaceVariant, contentColor = scheme.onSurface)
    val primary = if (darkArt) ButtonDefaults.buttonColors(containerColor = scheme.onSurface, contentColor = scheme.surface)
        else ButtonDefaults.buttonColors()
    val shape = RoundedCornerShape(WeaveUiTokens.actionRadius)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = if (compact) 10.dp else 22.dp),
        horizontalArrangement = Arrangement.spacedBy(WeaveUiTokens.itemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val main = actions.first()
        androidx.compose.material3.Button(
            onClick = { perform(main) },
            enabled = if (main == UpdateAction.CANCEL) canCancel else !blocked,
            modifier = Modifier.weight(1f).heightIn(min = WeaveUiTokens.actionHeight).testTag(main.tag),
            shape = shape, elevation = null, contentPadding = PaddingValues(10.dp),
            colors = when (main) {
                UpdateAction.CANCEL, UpdateAction.CHECK, UpdateAction.CLOSE -> quiet
                else -> primary
            },
        ) {
            Text(main.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
        for (action in actions.drop(1)) {
            val icon = when (action) {
                UpdateAction.SAVE -> WeaveIcons.Update
                UpdateAction.INSTALL, UpdateAction.DOWNLOAD -> WeaveIcons.Install
                else -> continue
            }
            androidx.compose.material3.Button(
                onClick = { perform(action) }, enabled = !blocked,
                modifier = Modifier.size(WeaveUiTokens.actionHeight).testTag(action.tag),
                shape = shape, elevation = null, contentPadding = PaddingValues(0.dp), colors = quiet,
            ) {
                Icon(icon, localizedContentDescription(action.label), Modifier.size(22.dp))
            }
        }
    }
}
