package io.weave.client.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.subscription.SourceCadenceMetadata
import io.weave.client.subscription.SourceCadenceEvidence
import io.weave.client.subscription.SourceCadenceEligibility
import io.weave.client.subscription.evidence
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.weave.client.subscription.SourceCadence
import io.weave.client.subscription.SourceCadenceSubmission
import io.weave.client.subscription.submitSourceCadence
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.subscription.SubscriptionUpdateScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class CadenceRead(
    val metadata: SourceCadenceMetadata, val global: Int, val unmetered: Boolean, val readAt: Long,
)

@Composable
internal fun SourceCadenceEvidenceSummary(evidence: SourceCadenceEvidence) {
    if (evidence.effectiveHours > 0) {
        Text(stringResource(R.string.cadence_evidence_interval, evidence.effectiveHours),
            Modifier.testTag("cadence-effective"), translate = false)
    }
    Text(stringResource(when (evidence.eligibility) {
        SourceCadenceEligibility.GLOBAL_OFF -> R.string.cadence_evidence_global_off
        SourceCadenceEligibility.PAUSED -> R.string.cadence_evidence_paused
        SourceCadenceEligibility.CLOCK_UNKNOWN -> R.string.cadence_evidence_clock
        SourceCadenceEligibility.DUE -> R.string.cadence_evidence_due
        SourceCadenceEligibility.WAITING -> R.string.cadence_evidence_waiting
    }), Modifier.testTag("cadence-status"), translate = false)
    if (evidence.effectiveHours > 0) {
        Text(stringResource(if (evidence.unmeteredOnly) R.string.cadence_evidence_unmetered
            else R.string.cadence_evidence_conditions), Modifier.testTag("cadence-conditions"), translate = false)
    }
}

@Composable
internal fun SourceCadenceDialog(id: String, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var initial by rememberToolDraft(id) { mutableStateOf<Pair<String, SourceCadence>?>(null) }
    var selected by rememberToolDraft(id) { mutableStateOf(SourceCadence.INHERIT) }
    var alertsAtOpen by rememberToolDraft(id) { mutableStateOf(false) }
    var alerts by rememberToolDraft(id) { mutableStateOf(false) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var schedulingPending by rememberToolDraft(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    var cadenceRead by remember(id) { mutableStateOf<CadenceRead?>(null) }
    LaunchedEffect(id) {
        try {
            val (value, policy, read) = withContext(Dispatchers.IO) {
                val store = SubscriptionSecretStore(context)
                io.weave.client.data.ProfileStorage.access(context) {
                    val (global, unmetered) = RuntimeSettingsStore(context).subscriptionAutoUpdateSchedule()
                    Triple(store.readCadence(id), store.readAlerts(id),
                        CadenceRead(store.readCadenceMetadata(id), global, unmetered, System.currentTimeMillis()))
                }
            }
            if (initial == null) {
                initial = value; selected = value.second; alertsAtOpen = policy.enabled; alerts = policy.enabled
            }
            // Do not combine a preserved draft with a different restored profile.
            if (initial?.first == value.first) cadenceRead = read
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { error = "无法读取此订阅设置" }
    }
    val changed = initial?.second != selected || alerts != alertsAtOpen
    WeaveFormSheet(locked = busy, onDismissRequest = { if (!busy) close() }, title = { Text("此订阅的更新周期") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            SourceCadence.entries.forEach { item ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected == item, enabled = initial != null && !busy,
                    role = Role.RadioButton, onClick = { selected = item }), verticalAlignment = Alignment.CenterVertically) {
                    WeaveChoiceMark(selected == item)
                    Spacer(Modifier.width(12.dp))
                    Text(item.label)
                }
            }
            cadenceRead?.let { read ->
                SourceCadenceEvidenceSummary(selected.evidence(read.readAt, read.metadata, read.global, read.unmetered))
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(alerts, enabled = initial != null && !busy,
                role = Role.Checkbox, onValueChange = { alerts = it }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(alerts, onCheckedChange = null)
                Text("自动更新时提醒流量和到期")
            }
            val status = error ?: if (schedulingPending) "Android 未能应用已保存的更新计划。" else null
            status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        } },
        confirmButton = { Button(enabled = initial != null && (changed || schedulingPending) && !busy, onClick = {
            val base = initial ?: return@Button
            val next = selected
            val nextAlerts = alerts
            val oldAlerts = alertsAtOpen
            busy = true
            error = null
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val save: (() -> Unit)? = if (!changed) null else {
                            { SubscriptionSecretStore(context).saveSourcePolicy(id, base.first, base.second, next, oldAlerts, nextAlerts) }
                        }
                        submitSourceCadence(save) { SubscriptionUpdateScheduler.sync(context) }
                    }
                    when (result) {
                        SourceCadenceSubmission.SAVE_FAILED -> error = "保存失败，请重新打开"
                        SourceCadenceSubmission.SCHEDULE_PENDING -> {
                            initial = base.first to next
                            alertsAtOpen = nextAlerts
                            schedulingPending = true
                        }
                        SourceCadenceSubmission.DONE -> close()
                    }
                } finally { busy = false }
            }
        }) { Text(if (schedulingPending && !changed) "重试安排" else "保存") } },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text(if (schedulingPending && !changed) "关闭" else "取消") } })
}
