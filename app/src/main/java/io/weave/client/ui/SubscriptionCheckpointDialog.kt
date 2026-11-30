package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import java.text.DateFormat
import java.util.Date
import androidx.compose.ui.platform.LocalContext
import io.weave.client.subscription.SubscriptionSecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SubscriptionCheckpointDialog(id: String, close: () -> Unit, preview: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var base by remember(id) { mutableStateOf<SubscriptionSecretStore.CheckpointState?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        try { base = withContext(Dispatchers.IO) { SubscriptionSecretStore(context).checkpointState(id) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "无法读取恢复点" }
    }
    fun edit(remove: String? = null) {
        val current = base ?: return
        busy = true
        scope.launch {
            try {
                base = withContext(Dispatchers.IO) { SubscriptionSecretStore(context).changeCheckpoint(id, current, keep = remove == null, removeGeneration = remove) }
                error = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "订阅可能已变化，请重新打开" }
            finally { busy = false }
        }
    }
    WeaveDialog(onDismissRequest = { if (!busy) close() }, title = { Text("本地恢复点") },
        text = { Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val current = base
            if (current == null && error == null) Text("正在读取")
            if (current != null) {
                Text(stringResource(R.string.subscription_checkpoint_retention), translate = false)
                if (current.history.isEmpty()) Text("未保存恢复点")
                current.history.forEachIndexed { index, checkpoint ->
                    HorizontalDivider()
                    Text(stringResource(if (index == 0) R.string.subscription_checkpoint_latest else
                        R.string.subscription_checkpoint_earlier), style = MaterialTheme.typography.titleSmall, translate = false)
                    checkpoint.details?.let { details ->
                        val locale = LocalResources.current.configuration.locales[0]
                        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
                            .format(Date(details.savedAtMillis))
                        Text(stringResource(R.string.subscription_checkpoint_details, time, details.nodeCount), translate = false)
                    }
                    if (checkpoint.generation == current.generation) Text("当前版本已保存")
                    Column {
                        if (checkpoint.generation != current.generation) {
                            TextButton(enabled = !busy, onClick = { preview(checkpoint.generation) }) { Text("预览恢复差异") }
                        }
                        TextButton(enabled = !busy, onClick = { edit(checkpoint.generation) }) { Text("清除恢复点") }
                    }
                }
                if (current.history.none { it.generation == current.generation }) {
                    if (current.history.size == 2) {
                        Text(stringResource(R.string.subscription_checkpoint_replaces_oldest), translate = false)
                    }
                    TextButton(enabled = !busy, onClick = { edit() }) { Text("保存当前版本") }
                }
            }
            error?.let { Text(it) }
        } }, confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("关闭") } })
}
