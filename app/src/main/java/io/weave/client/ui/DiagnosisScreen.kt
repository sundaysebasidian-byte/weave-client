package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.core.diagnostics.ConnectionDiagnosis
import io.weave.client.core.diagnostics.DiagnosisStep
import io.weave.client.core.diagnostics.DiagnosisTarget
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.NetworkRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class DiagnosisRequest(val address: String = "", val app: InstalledApp? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiagnosisScreen(
    request: DiagnosisRequest, apps: List<InstalledApp>, appsStatus: InstalledAppsStatus, record: NetworkRecord?,
    run: suspend (DiagnosisTarget, InstalledApp?) -> ConnectionDiagnosis, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var address by remember(request) { mutableStateOf(request.address) }
    var app by remember(request) { mutableStateOf(request.app) }
    var picking by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var result by remember(request) { mutableStateOf<ConnectionDiagnosis?>(null) }
    val target = remember(address) { DiagnosisTarget.parse(address) }
    fun start(focus: FocusManager) {
        val chosen = target ?: return
        if (running) return
        focus.clearFocus()
        running = true
        failed = false
        result = null
        scope.launch {
            try {
                result = run(chosen, app)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                running = false
            }
        }
    }
    WeaveToolScreen(title = stringResource(R.string.diag_title), onDismiss = onDismiss, secure = true) {
        // Read inside the dialog: the page underneath has its own focus and keyboard.
        val focus = LocalFocusManager.current
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = address, onValueChange = { address = it.take(512); result = null; failed = false },
                label = { Text(stringResource(R.string.diag_input), translate = false) },
                enabled = !running, singleLine = true, isError = address.isNotBlank() && target == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { start(focus) }),
                modifier = Modifier.fillMaxWidth().testTag("diagnosis-input"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = app != null, enabled = !running,
                    onClick = { if (app == null) picking = true else { app = null; result = null } },
                    label = { Text(app?.label ?: stringResource(R.string.diag_app), translate = false) },
                    trailingIcon = if (app == null) null else ({ Icon(Icons.Rounded.Close, localizedContentDescription("清除")) }),
                    modifier = Modifier.testTag("diagnosis-app"),
                )
                // An app has no single address, so offer the ones it was actually seen using.
                val recent = remember(record, app) {
                    val name = app?.packageName ?: return@remember emptyList()
                    record?.requests.orEmpty().filter { it.process == name && it.network == "tcp" }
                        .sortedByDescending { it.reason != null }.map { it.destination }.distinct().take(5)
                }
                recent.forEach { host ->
                    FilterChip(selected = address == host, enabled = !running, onClick = { address = host; result = null },
                        label = { Text(host, translate = false) })
                }
            }
            Button(onClick = { start(focus) }, enabled = target != null && !running,
                modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("diagnosis-run")) {
                Text(stringResource(R.string.diag_run), translate = false)
            }
            Text(stringResource(R.string.diag_note), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, translate = false)
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) WeaveNotice(Icons.Rounded.Warning, stringResource(R.string.diag_error), WeaveStatusTone.CRITICAL,
                translateMessage = false)
            result?.let { DiagnosisResult(it) }
        }
    }
    if (picking) AppPickerDialog(
        apps = apps, status = appsStatus, onDismiss = { picking = false },
        onSelect = { name -> app = apps.find { it.packageName == name }; result = null; picking = false },
    )
}

@Composable
private fun DiagnosisResult(result: ConnectionDiagnosis) {
    val verdict = result.verdict
    val tone = when (verdict) {
        ConnectionDiagnosis.Verdict.OK -> WeaveStatusTone.POSITIVE
        ConnectionDiagnosis.Verdict.UNVERIFIED, ConnectionDiagnosis.Verdict.RULE -> WeaveStatusTone.CAUTION
        else -> WeaveStatusTone.CRITICAL
    }
    WeaveNotice(
        icon = if (verdict == ConnectionDiagnosis.Verdict.OK) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
        message = stringResource(when (verdict) {
            ConnectionDiagnosis.Verdict.OK -> R.string.diag_ok_verdict
            ConnectionDiagnosis.Verdict.UNVERIFIED -> R.string.diag_unverified
            ConnectionDiagnosis.Verdict.LOCAL -> R.string.diag_v_local
            ConnectionDiagnosis.Verdict.DNS -> R.string.diag_v_dns
            ConnectionDiagnosis.Verdict.RULE -> R.string.diag_v_rule
            ConnectionDiagnosis.Verdict.NODE -> R.string.diag_v_node
            ConnectionDiagnosis.Verdict.TARGET -> R.string.diag_v_target
        }),
        tone = tone, translateMessage = false,
        modifier = Modifier.testTag("diagnosis-verdict").semantics { liveRegion = LiveRegionMode.Polite },
    )
    WeaveToolSection {
        StepRow(stringResource(R.string.diag_local),
            stringResource(if (result.localValidated) R.string.diag_ok else R.string.diag_unvalidated),
            if (result.localValidated) WeaveStatusTone.POSITIVE else WeaveStatusTone.CAUTION)
        WeaveInsetDivider()
        StepRow("DNS", stepText(result.dns), stepTone(result.dns))
        WeaveInsetDivider()
        StepRow(stringResource(R.string.diag_rule), ConnectionRowLabel.format(result.rule, result.chain),
            if (result.exit == ConnectionDiagnosis.Exit.REJECT) WeaveStatusTone.CAUTION else WeaveStatusTone.NEUTRAL)
        WeaveInsetDivider()
        StepRow(stringResource(R.string.diag_node), stepText(result.node), stepTone(result.node))
        WeaveInsetDivider()
        StepRow(stringResource(R.string.diag_target), stepText(result.target), stepTone(result.target))
    }
}

@Composable
internal fun stepText(step: DiagnosisStep): String = when (step.state) {
    DiagnosisStep.State.OK -> "${stringResource(R.string.diag_ok)} · ${elapsedText(step.elapsedMs)}"
    DiagnosisStep.State.FAILED -> "${reasonText(step.reason ?: FailureReason.OTHER)} · ${elapsedText(step.elapsedMs)}"
    DiagnosisStep.State.SKIPPED -> stringResource(R.string.diag_skipped)
}

internal fun stepTone(step: DiagnosisStep) = when (step.state) {
    DiagnosisStep.State.OK -> WeaveStatusTone.POSITIVE
    DiagnosisStep.State.FAILED -> WeaveStatusTone.CRITICAL
    DiagnosisStep.State.SKIPPED -> WeaveStatusTone.NEUTRAL
}

@Composable
internal fun StepRow(label: String, value: String, tone: WeaveStatusTone) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top,
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(0.38f), translate = false)
        Text(value, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(0.62f), translate = false,
            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers),
            color = if (tone == WeaveStatusTone.NEUTRAL) MaterialTheme.colorScheme.onSurfaceVariant else weaveToneColor(tone))
    }
}
