package io.weave.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.weave.client.R
import io.weave.client.domain.WeavePalette
import io.weave.client.transfer.AppearanceExchange
import io.weave.client.transfer.AppearanceIdentity
import io.weave.client.transfer.AppearanceInbox
import io.weave.client.transfer.ReviewedPaletteChange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LookStep { HOME, SEND, RECEIVE, SIGNED, PREVIEW, DONE }
private const val TRUST_PREFS = "appearance-exchange-v1"
private const val PIN = "peer"
private const val GENERATION = "epoch"

@Composable
internal fun AppearanceExchangeDialog(
    palette: WeavePalette,
    select: (WeavePalette) -> Unit,
    writeClipboard: (Context, ClipData) -> Unit = { context, clip ->
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    },
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(TRUST_PREFS, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val currentPalette by rememberUpdatedState(palette)
    val copy = rememberAppOwnedCopy()
    val inbox = remember { AppearanceInbox() }
    var step by remember { mutableStateOf(LookStep.HOME) }
    var trusted by remember { mutableStateOf(prefs.getString(PIN, null)) }
    var generation by remember { mutableLongStateOf(0L) }
    var input by rememberToolDraft { mutableStateOf("") }
    var outgoing by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<AppearanceExchange.Preview?>(null) }
    var change by remember { mutableStateOf<ReviewedPaletteChange?>(null) }
    var lastGroup by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    fun copyOutput() {
        val clip = ClipData.newPlainText("Weave", outgoing)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        writeClipboard(context, clip)
        copied = true
    }

    val canGoBack = step == LookStep.SEND || step == LookStep.RECEIVE
    WeaveFormSheet(locked = busy, 
        onDismissRequest = { if (!busy) dismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, dismissOnBackPress = !canGoBack),
        title = { Text(stringResource(R.string.look_exchange), translate = false) },
        text = {
            BackHandler(enabled = canGoBack && !busy) {
                step = LookStep.HOME
                input = ""
                failed = false
                copied = false
            }
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (step) {
                    LookStep.HOME -> {
                        Text(stringResource(R.string.look_scope), translate = false)
                        WeavePrimaryAction(onClick = {
                            trusted = prefs.getString(PIN, null)
                            generation = prefs.getLong(GENERATION, 0)
                            outgoing = inbox.begin()
                            step = LookStep.RECEIVE
                        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.look_receive), translate = false) }
                        OutlinedButton(onClick = { step = LookStep.SEND },
                            modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.actionHeight),
                            shape = RoundedCornerShape(WeaveUiTokens.actionRadius)) {
                            Text(stringResource(R.string.look_send), translate = false)
                        }
                        trusted?.let { pin ->
                            Text(stringResource(R.string.look_trusted, AppearanceExchange.displayPin(pin)), translate = false)
                            TextButton(onClick = {
                                // Local trust operations and the final palette comparison are serialized on the UI thread.
                                prefs.edit().remove(PIN).putLong(GENERATION, prefs.getLong(GENERATION, 0) + 1).apply()
                                inbox.close()
                                trusted = null
                            }) { Text(stringResource(R.string.look_revoke), translate = false) }
                        }
                    }
                    LookStep.SEND, LookStep.RECEIVE -> {
                        val send = step == LookStep.SEND
                        Text(stringResource(if (send) R.string.look_send_help else R.string.look_receive_help), translate = false)
                        if (!send) OutlinedButton(onClick = ::copyOutput, enabled = !busy) {
                            Text(stringResource(if (copied) R.string.look_copied else R.string.look_copy_request), translate = false)
                        }
                        PrivateInput {
                            OutlinedTextField(input, { input = it.take(513); failed = false }, Modifier.fillMaxWidth(),
                                enabled = !busy, maxLines = 3,
                                label = { Text(stringResource(if (send) R.string.look_request else R.string.look_response), translate = false) })
                        }
                        Button(enabled = !busy && input.isNotBlank(), onClick = { work {
                            val entered = input.trim()
                            if (send) {
                                val local = currentPalette
                                val response = withContext(Dispatchers.IO) {
                                    AppearanceExchange.reply(entered, local, AppearanceIdentity.load())
                                }
                                outgoing = response.text
                                fingerprint = AppearanceExchange.displayPin(response.pin)
                                copied = false
                                step = LookStep.SIGNED
                            } else {
                                val item = withContext(Dispatchers.Default) { inbox.review(entered, trusted) }
                                preview = item
                                change = ReviewedPaletteChange(currentPalette, item.palette)
                                step = LookStep.PREVIEW
                            }
                        } }) { Text(stringResource(if (send) R.string.look_sign else R.string.look_check), translate = false) }
                    }
                    LookStep.SIGNED -> {
                        Text(stringResource(R.string.look_signed), translate = false)
                        Text(fingerprint, translate = false)
                        OutlinedButton(onClick = ::copyOutput) {
                            Text(stringResource(if (copied) R.string.look_copied else R.string.look_copy_response), translate = false)
                        }
                    }
                    LookStep.PREVIEW -> {
                        val item = requireNotNull(preview)
                        val proposed = requireNotNull(change)
                        Text(stringResource(R.string.look_preview, copy(proposed.before.label), copy(item.palette.label)), translate = false)
                        if (!proposed.canApply(palette)) {
                            Text(stringResource(R.string.look_conflict), translate = false, color = MaterialTheme.colorScheme.error)
                        }
                        val pin = AppearanceExchange.displayPin(item.pin)
                        val confirmed = lastGroup.equals(pin.substringAfterLast(' '), ignoreCase = true)
                        if (trusted == null) {
                            Text(stringResource(R.string.look_compare, pin.substringBeforeLast(' ')), translate = false)
                            OutlinedTextField(lastGroup, { lastGroup = it.take(4) }, singleLine = true,
                                label = { Text(stringResource(R.string.look_last_group), translate = false) })
                        } else Text(stringResource(R.string.look_trusted, pin), translate = false)
                        Button(enabled = !busy && proposed.canApply(palette) && (trusted != null || confirmed), onClick = { work {
                            check(proposed.canApply(currentPalette))
                            check(generation == prefs.getLong(GENERATION, 0) && prefs.getString(PIN, null) == trusted)
                            inbox.accept(item, trusted, confirmed)
                            if (trusted == null) prefs.edit().putString(PIN, item.pin).apply()
                            proposed.apply(currentPalette, select)
                            step = LookStep.DONE
                        } }) {
                            Text(stringResource(if (trusted == null) R.string.look_trust_apply else R.string.look_apply), translate = false)
                        }
                    }
                    LookStep.DONE -> {
                        Text(stringResource(R.string.look_done), translate = false)
                        change?.let { item ->
                            if (palette == item.after && item.before != item.after) {
                                TextButton(onClick = { select(item.before); change = null }) {
                                    Text(stringResource(R.string.look_undo), translate = false)
                                }
                            }
                        }
                    }
                }
                if (failed) Text(stringResource(R.string.look_error), translate = false, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            // Leaving is the quiet choice; only a finished exchange makes it the thing to press.
            if (step == LookStep.DONE) Button(onClick = dismiss, enabled = !busy) { Text("完成") }
            else TextButton(onClick = dismiss, enabled = !busy) { Text("取消") }
        },
        dismissButton = if (canGoBack) {
            {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        step = LookStep.HOME
                        input = ""
                        failed = false
                        copied = false
                    },
                ) { Text("返回") }
            }
        } else null,
    )
}
