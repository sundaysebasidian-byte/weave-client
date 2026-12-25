package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.weave.client.R
import io.weave.client.subscription.ManualNodeDraft
import io.weave.client.subscription.ManualProtocol
import io.weave.client.subscription.ManualProxyDraft
import io.weave.client.subscription.ManualSocksNode
import io.weave.client.subscription.SubscriptionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ManualNodeDialog(id: String?, copying: Boolean, load: suspend () -> SubscriptionRepository.ManualEditor,
    save: suspend (SubscriptionRepository.ManualEditor?, ManualNodeDraft) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var expected by rememberToolDraft(id) { mutableStateOf<SubscriptionRepository.ManualEditor?>(null) }
    var protocol by rememberSaveable(id) { mutableStateOf(ManualProtocol.SOCKS) }
    var tls by rememberSaveable(id) { mutableStateOf(false) }
    var transport by rememberSaveable(id) { mutableStateOf("tcp") }
    var path by rememberToolDraft(id) { mutableStateOf("") }
    var wsHost by rememberToolDraft(id) { mutableStateOf("") }
    var udp by rememberSaveable(id) { mutableStateOf<Boolean?>(null) }
    var sni by rememberToolDraft(id) { mutableStateOf("") }
    var cipher by rememberSaveable(id) { mutableStateOf(ManualNodeDraft.ciphers.first()) }
    val changedServer = stringResource(R.string.net_manual_changed)
    var name by rememberSaveable(id) { mutableStateOf("") }
    var host by rememberToolDraft(id) { mutableStateOf("") }
    var port by rememberSaveable(id) { mutableStateOf("") }
    var user by rememberToolDraft(id) { mutableStateOf("") }
    // Retained in memory only and never revealed in the UI.
    var secret by rememberToolDraft(id) { mutableStateOf("") }
    var failed by remember(id) { mutableStateOf(false) }
    var saving by remember(id) { mutableStateOf(false) }
    var message by remember(id) { mutableStateOf<String?>(null) }
    var credentialsChanged by rememberToolDraft(id) { mutableStateOf(false) }
    val ready = id == null || expected != null

    LaunchedEffect(id) {
        if (id != null && expected == null) {
            try {
                val stored = load()
                name = stored.node.name; host = stored.node.host; port = stored.node.port
                protocol = stored.node.protocol
                tls = stored.node.tls
                sni = stored.node.sni
                cipher = stored.node.cipher
                transport = stored.node.transport
                path = stored.node.transportPath
                wsHost = stored.node.wsHost
                udp = stored.node.udp
                expected = stored
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
    }
    WeaveFormSheet(locked = saving, onDismissRequest = { if (!saving) close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = {
            if (id == null || copying) Text(stringResource(if (copying) R.string.net_copy_short else R.string.net_manual_add), translate = false)
            else Text("编辑连接参数")
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failed) Text(stringResource(R.string.net_copy_invalid), translate = false, color = MaterialTheme.colorScheme.error)
                else if (!ready) WeaveBusy()
                else {
                    if (id == null && !saving) {
                        ChoiceChips(ManualProtocol.entries, protocol, { it.label }) { next ->
                            if (protocol != next) {
                                protocol = next
                                tls = next.requiresTls || next.usesId
                                sni = ""
                                transport = "tcp"
                                path = ""
                                wsHost = ""
                                udp = null
                                user = ""
                                secret = ""
                                message = null
                            }
                        }
                    } else Text(protocol.label, translate = false)
                    Text(stringResource(R.string.net_manual_note), translate = false, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(name, { name = it.take(65) }, Modifier.fillMaxWidth(), enabled = (id == null || copying) && !saving,
                        label = { Text("节点名称") }, singleLine = true)
                    PrivateInput {
                        OutlinedTextField(host, { host = it.take(254) }, Modifier.fillMaxWidth(), enabled = !saving,
                            label = { Text("服务器域名或 IPv4") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    }
                    OutlinedTextField(port, { port = it.take(6) }, Modifier.fillMaxWidth(), enabled = !saving,
                        label = { Text("端口") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    if (protocol.supportsTls) ControlSwitch("TLS", tls, enabled = !saving) { if (!saving) tls = it }
                    if (tls) PrivateInput {
                        OutlinedTextField(sni, { sni = it.take(254) }, Modifier.fillMaxWidth(), enabled = !saving,
                            label = { Text("SNI", translate = false) }, singleLine = true)
                    }
                    if (protocol.usesId || protocol == ManualProtocol.TROJAN) {
                        ChoiceChips(listOf("tcp", "ws", "grpc"), transport, { it.uppercase() }, enabled = !saving) {
                            if (!saving && transport != it) {
                                transport = it
                                path = if (it == "ws") "/" else ""
                                wsHost = ""
                            }
                        }
                        if (transport != "tcp") PrivateInput {
                            OutlinedTextField(path, { path = it.take(512) }, Modifier.fillMaxWidth(),
                                enabled = !saving, singleLine = true,
                                label = { Text(if (transport == "ws") "WebSocket · Path" else "gRPC · Service", translate = false) })
                        }
                        if (transport == "ws") PrivateInput {
                            OutlinedTextField(wsHost, { wsHost = it.take(254) }, Modifier.fillMaxWidth(),
                                enabled = !saving, singleLine = true, label = { Text("WebSocket · Host", translate = false) })
                        }
                    }
                    if (protocol.usesId || protocol == ManualProtocol.TROJAN || protocol == ManualProtocol.SHADOWSOCKS) {
                        ChoiceChips(listOf(null, true, false), udp, {
                            when (it) {
                                null -> "UDP · Auto"
                                true -> "UDP ✓"
                                false -> "UDP ×"
                            }
                        }, enabled = !saving) { if (!saving) udp = it }
                    }
                    if (protocol == ManualProtocol.SHADOWSOCKS) {
                        ChoiceChips(ManualNodeDraft.ciphers, cipher, { it }, enabled = !saving) { if (!saving) cipher = it }
                    }
                    if (id != null && !credentialsChanged) {
                        TextButton(onClick = { credentialsChanged = true }, enabled = !saving) { Text("替换或移除认证") }
                    } else {
                        if (protocol.usesUser) PrivateInput {
                            OutlinedTextField(user, { user = it.take(256) }, Modifier.fillMaxWidth(), enabled = !saving,
                                label = { Text("用户名") }, singleLine = true)
                        }
                        PrivateInput {
                            OutlinedTextField(secret, { secret = it.take(256) }, Modifier.fillMaxWidth(), enabled = !saving,
                                label = { Text(if (protocol.usesId) "UUID" else "密码") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        }
                        if (protocol.usesUser) Text("无需认证时，两项都留空。")
                    }
                    if (id != null && !copying) Text("若此节点正在使用，重新连接后应用新参数。")
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                modifier = Modifier.testTag("manual-node-save"),
                enabled = ready && !saving && name.isNotBlank() && host.isNotBlank() && port.isNotBlank(),
                onClick = {
                    val previous = expected
                    val keep = previous?.node?.takeUnless { credentialsChanged }
                    if (keep != null && keep.password.isNotEmpty() && (host.trim() != keep.host ||
                            port.trim() != keep.port || tls != keep.tls || sni.trim() != keep.sni ||
                            keep.transport != transport || keep.transportPath != path || keep.wsHost != wsHost)) {
                        message = changedServer
                        credentialsChanged = true
                        return@Button
                    }
                    val account = keep?.user ?: user
                    val password = keep?.password ?: secret
                    val draft = if (protocol == ManualProtocol.SOCKS) {
                        ManualSocksNode(name.trim(), host.trim(), port.trim(), account, password)
                    } else ManualProxyDraft(protocol, name.trim(), host.trim(), port.trim(), account, password,
                        tls, if (tls) sni.trim() else "", cipher, transport, path, wsHost, udp)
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
