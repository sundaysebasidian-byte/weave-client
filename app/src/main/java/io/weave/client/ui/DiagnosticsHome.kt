package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.saveable.rememberSaveable
import io.weave.client.domain.DashboardState
import io.weave.client.domain.RoutingMode
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.diagnostics.ConnectionDiagnosis
import io.weave.client.core.diagnostics.DiagnosisStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Starts the connection from a tool that needs it. Null where there is nothing to start. */
internal val LocalConnectAction = staticCompositionLocalOf<(() -> Unit)?> { null }

internal val LocalOfflineBar = staticCompositionLocalOf<(@Composable (() -> Unit) -> Unit)?> { null }

@Composable
internal fun OfflineBar(state: DashboardState, connect: () -> Unit, chooseExit: () -> Unit, mode: (RoutingMode) -> Unit) {
    val copy = rememberAppOwnedCopy()
    var editing by rememberSaveable { mutableStateOf(false) }
    val target = when {
        state.routingMode == RoutingMode.DIRECT -> copy("直连")
        state.hasUsableSubscription == false -> copy("选择出口")
        else -> state.defaultRouteTarget?.exitLabel(copy) ?: copy("自动选择")
    }
    ToolCapsule(target, copy(state.routingMode.label), copy("连接"), Icons.Rounded.PowerSettingsNew,
        "connect", { editing = true }, run = connect)
    if (editing) WeaveFormSheet(
        onDismissRequest = { editing = false },
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                ChoiceChips(RoutingMode.entries, state.routingMode, { copy(it.label) }, select = mode)
                if (state.routingMode != RoutingMode.DIRECT) {
                    WeaveActionRow(WeaveIcons.Servers, target, { editing = false; chooseExit() }, translateTitle = false)
                }
            }
        },
    )
}

@Composable
internal fun NeedsConnection(content: @Composable ColumnScope.() -> Unit = {}) {
    val connect = LocalConnectAction.current
    val bar = LocalOfflineBar.current
    val title = stringResource(R.string.sp_offline)
    Column(Modifier.fillMaxWidth()) {
        ToolStage(bar = {
            if (connect != null) {
                if (bar != null) bar(connect)
                else Button(connect, Modifier.testTag("connect-run")) { Text("连接") }
            }
        }) {
            LooseStrands(stringResource(R.string.tool_summary, title, stringResource(R.string.rec_need_vpn)))
            ToolNumber(title, size = 34, numeric = false)
            content()
        }
    }
}

/** The current values behind the diagnostics tiles. Null means there is no reading. */
@Immutable
internal data class DiagnosticsGlance(
    val connected: Boolean = false,
    val connections: Int? = null,
    val recording: Boolean? = null,
    val latencyMs: Int? = null,
    val privacy: String? = null,
    val connectionRevision: Long = 0L,
)

private class PathCheckStatus {
    var result by mutableStateOf<ConnectionDiagnosis?>(null)
    var failed by mutableStateOf(false)
}

/** This phone, the node and a website on one line; a tap on a stretch walks the whole line and colours it. */
@Composable
internal fun DiagnosisPathCard(
    connected: Boolean, check: suspend () -> ConnectionDiagnosis, onOpenDetails: () -> Unit, modifier: Modifier = Modifier,
    connectionRevision: Long = 0L,
) {
    // Retain only completed checks. A new tunnel invalidates the result even if we missed the disconnect.
    val status = rememberToolDraft(connected, connectionRevision) { PathCheckStatus() }
    val scope = key(status) { rememberCoroutineScope() }
    val connect = LocalConnectAction.current
    var running by remember(status) { mutableStateOf(false) }
    fun run() {
        if (running) return
        if (!connected) {
            connect?.invoke()
            return
        }
        running = true
        status.failed = false
        status.result = null
        scope.launch {
            try {
                val answer = check()
                ensureActive()
                status.result = answer
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                status.failed = true
            } finally {
                running = false
            }
        }
    }
    val quiet = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    @Composable fun tint(step: DiagnosisStep?) = when (step?.state) {
        null, DiagnosisStep.State.SKIPPED -> quiet
        else -> weaveToneColor(stepTone(step))
    }
    val answer = status.result
    WeaveToolSection(modifier.testTag("diagnosis-path")) {
        PathRow(Modifier.padding(top = 8.dp)) {
            PathStop(
                Icons.Rounded.PhoneAndroid, stringResource(R.string.diag_local), tint =
                    if (answer == null) quiet else weaveToneColor(if (answer.localValidated) WeaveStatusTone.POSITIVE else WeaveStatusTone.CAUTION),
                onClick = ::run,
            )
            Stretch(tint(answer?.node), !connected || answer?.node?.failed == true, running, "path-node", ::run)
            PathStop(WeaveIcons.Servers, stringResource(R.string.diag_node), Modifier.testTag("path-exit"), tint = tint(answer?.node), onClick = ::run)
            Stretch(tint(answer?.target), !connected || answer?.target?.failed == true, running, "path-target", ::run)
            PathStop(Icons.Rounded.Public, stringResource(R.string.diag_target), Modifier.testTag("path-site"), tint = tint(answer?.target)) { onOpenDetails() }
        }
        val verdict = answer?.verdict
        if (status.failed || verdict != null) Text(
            stringResource(if (verdict == null) R.string.diag_error else diagnosisVerdict(verdict)),
            Modifier.fillMaxWidth().testTag("path-verdict").semantics { liveRegion = LiveRegionMode.Polite },
            translate = false, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            color = when (verdict) {
                ConnectionDiagnosis.Verdict.OK -> MaterialTheme.colorScheme.onSurfaceVariant
                ConnectionDiagnosis.Verdict.UNVERIFIED -> weaveToneColor(WeaveStatusTone.CAUTION)
                else -> MaterialTheme.colorScheme.error
            },
        )
    }
}

@Composable
private fun RowScope.Stretch(color: Color, dashed: Boolean, running: Boolean, tag: String, onClick: () -> Unit) {
    val label = stringResource(R.string.diag_run)
    Box(
        // Let PathLine set the height shared with the padded circles, independent of the labels.
        Modifier.weight(1f).heightIn(min = WeaveUiTokens.minTouchTarget).clip(CircleShape)
            .clickable(enabled = !running, role = Role.Button, onClick = onClick)
            .testTag(tag).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        PathLine(color, Modifier.fillMaxWidth(), dashed)
        Box(Modifier.size(26.dp).background(MaterialTheme.colorScheme.surface, CircleShape), contentAlignment = Alignment.Center) {
            if (running) WeaveBusy(Modifier.size(16.dp)) else Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp).mirrorInRtl(), tint = color)
        }
    }
}

internal fun diagnosisVerdict(verdict: ConnectionDiagnosis.Verdict): Int = when (verdict) {
    ConnectionDiagnosis.Verdict.OK -> R.string.diag_ok_verdict
    ConnectionDiagnosis.Verdict.UNVERIFIED -> R.string.diag_unverified
    ConnectionDiagnosis.Verdict.LOCAL -> R.string.diag_v_local
    ConnectionDiagnosis.Verdict.DNS -> R.string.diag_v_dns
    ConnectionDiagnosis.Verdict.RULE -> R.string.diag_v_rule
    ConnectionDiagnosis.Verdict.NODE -> R.string.diag_v_node
    ConnectionDiagnosis.Verdict.TARGET -> R.string.diag_v_target
}
