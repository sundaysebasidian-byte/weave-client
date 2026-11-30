package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.weave.client.subscription.ManualSocksNode
import io.weave.client.subscription.SubscriptionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ManualSocksNodeDialog(id: String?, load: suspend () -> SubscriptionRepository.ManualEditor,
    save: suspend (SubscriptionRepository.ManualEditor?, ManualSocksNode) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var expected by remember(id) { mutableStateOf<SubscriptionRepository.ManualEditor?>(null) }
    var name by remember(id) { mutableStateOf("") }
    var host by remember(id) { mutableStateOf("") }
    var port by remember(id) { mutableStateOf("") }
    var user by remember(id) { mutableStateOf("") }
    // Not saved across recreation and never revealed in the UI.
    var secret by remember(id) { mutableStateOf("") }
    var failed by remember(id) { mutableStateOf(false) }
    var saving by remember(id) { mutableStateOf(false) }
    var message by remember(id) { mutableStateOf<String?>(null) }
    var credentialsChanged by remember(id) { mutableStateOf(false) }
    val ready = id == null || expected != null

    LaunchedEffect(id) {
        if (id != null) {
            try {
                val stored = load()
                name = stored.node.name; host = stored.node.host; port = stored.node.port
                expected = stored
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
    }
    WeaveDialog(onDismissRequest = { if (!saving) close() },
        title = { Text(if (id == null) "新建 SOCKS5 节点" else "编辑连接参数") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failed) Text("无法读取手动节点", color = MaterialTheme.colorScheme.error)
                else if (!ready) CircularProgressIndicator()
                else {
                    Text("仅支持 TCP。此节点不会自动加入默认或跨订阅出口。")
                    OutlinedTextField(name, { name = it.take(65) }, Modifier.fillMaxWidth(), enabled = id == null && !saving,
                        label = { Text("节点名称") }, singleLine = true)
                    OutlinedTextField(host, { host = it.take(254) }, Modifier.fillMaxWidth(), enabled = !saving,
                        label = { Text("服务器域名或 IPv4") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(port, { port = it.take(6) }, Modifier.fillMaxWidth(), enabled = !saving,
                        label = { Text("端口") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    if (id != null && !credentialsChanged) {
                        TextButton(onClick = { credentialsChanged = true }, enabled = !saving) { Text("替换或移除认证") }
                    } else {
                        OutlinedTextField(user, { user = it.take(256) }, Modifier.fillMaxWidth(), enabled = !saving,
                            label = { Text("用户名") }, singleLine = true)
                        OutlinedTextField(secret, { secret = it.take(256) }, Modifier.fillMaxWidth(), enabled = !saving,
                            label = { Text("密码") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        Text("无需认证时，两项都留空。")
                    }
                    if (id != null) Text("若此节点正在使用，重新连接后应用新参数。")
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ready && !saving && name.isNotBlank() && host.isNotBlank() && port.isNotBlank(),
                onClick = {
                    val previous = expected
                    val draft = ManualSocksNode(name.trim(), host.trim(), port.trim(),
                        if (previous == null || credentialsChanged) user else previous.node.user,
                        if (previous == null || credentialsChanged) secret else previous.node.password)
                    if (runCatching { draft.materialize() }.isFailure) message = "请检查节点名称、地址、端口与认证"
                    else {
                        saving = true; message = null
                        scope.launch {
                            try { save(previous, draft); close() }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { message = "无法保存手动节点，请重新打开重试" }
                            finally { saving = false }
                        }
                    }
                },
            ) { Text("保存") }
        }, dismissButton = { TextButton(onClick = close, enabled = !saving) { Text("取消") } },
    )
}
