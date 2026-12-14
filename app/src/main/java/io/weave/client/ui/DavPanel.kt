package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.transfer.BackupCodec
import io.weave.client.transfer.DavAction
import io.weave.client.transfer.DavFolder
import java.text.DateFormat
import java.util.Date
import androidx.compose.ui.platform.LocalContext
import io.weave.client.transfer.DavSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal typealias DavExchange = (DavFolder?, DavAction, String?, CharArray) -> Unit

@Composable
internal fun DavPanel(passphrase: String, canExport: Boolean, versions: List<String>?, busy: Boolean, submit: DavExchange) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, enabled = !busy) { Text("WebDAV", translate = false) }
    if (!open) return
    val app = LocalContext.current.applicationContext
    val schedule = remember(app) { DavSync(app) }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<DavSync.Status?>(null) }
    var changing by remember { mutableStateOf(false) }
    LaunchedEffect(schedule, busy) { state = withContext(Dispatchers.IO) { schedule.status() } }
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember(address) { mutableStateOf("") }
    var invalid by remember(address, user, password) { mutableStateOf(false) }
    var listed by remember(address, user, password) { mutableStateOf(false) }
    var count by remember(versions) { mutableIntStateOf(6) }
    fun toggle(enable: Boolean) {
        if (changing || busy) return
        val destination = address
        val account = user
        val login = password
        changing = true
        scope.launch {
            try {
                state = withContext(Dispatchers.IO) {
                    if (enable) schedule.enable(destination, account, login, passphrase) else schedule.disable()
                    schedule.status()
                }
                password = ""
                invalid = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                invalid = true
            } finally { changing = false }
        }
    }
    fun run(action: DavAction, filename: String? = null) {
        val folder = try { DavFolder(address, user, password) } catch (_: Exception) {
            invalid = true
            return
        }
        listed = action == DavAction.LIST
        submit(folder, action, filename, if (listed) charArrayOf() else passphrase.toCharArray())
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.dav_info), translate = false, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(address, { address = it.take(2048) }, label = { Text(stringResource(R.string.dav_folder), translate = false) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), enabled = !busy,
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(user, { user = it.take(256) }, label = { Text(stringResource(R.string.dav_user), translate = false) },
            enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it.take(1024) }, label = { Text(stringResource(R.string.dav_password), translate = false) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = PasswordVisualTransformation(),
            enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (invalid) Text(stringResource(R.string.dav_invalid), translate = false, color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy && address.isNotBlank(), onClick = { run(DavAction.LIST) }) {
                Text(stringResource(R.string.dav_list), translate = false)
            }
            Button(enabled = !busy && canExport && address.isNotBlank() && (password.isBlank() || passphrase != password),
                onClick = { run(DavAction.UPLOAD) }) {
                Text(stringResource(R.string.dav_upload), translate = false)
            }
        }
        val status = state
        if (status != null) {
            Text(stringResource(R.string.dav_consent), translate = false, style = MaterialTheme.typography.bodySmall)
            if (status.enabled) {
                if (status.lastRun > 0) Text(DateFormat.getDateTimeInstance().format(Date(status.lastRun)), translate = false)
                if (status.failed) Text(stringResource(R.string.dav_error), translate = false, color = MaterialTheme.colorScheme.error)
                status.pending?.let { filename ->
                    TextButton(enabled = !busy && !changing && passphrase.length >= BackupCodec.MIN_PASSPHRASE_LENGTH,
                        onClick = { submit(null, DavAction.CACHED, filename, passphrase.toCharArray()) }) {
                        Text(stringResource(R.string.dav_pending), translate = false)
                    }
                }
                TextButton(onClick = { toggle(false) }, enabled = !busy && !changing) {
                    Text(stringResource(R.string.dav_stop), translate = false)
                }
            } else {
                OutlinedButton(onClick = { toggle(true) }, enabled = !busy && !changing && address.isNotBlank() &&
                    canExport && password != passphrase) {
                    Text(stringResource(R.string.dav_sync), translate = false)
                }
            }
        }
        if (listed && versions != null) {
            Text(stringResource(if (versions.isEmpty()) R.string.dav_empty else R.string.dav_choose), translate = false)
            val format = remember { DateFormat.getDateTimeInstance() }
            versions.take(count).forEach { name ->
                val time = name.split('-')[1].toLong()
                TextButton(enabled = !busy && passphrase.length >= BackupCodec.MIN_PASSPHRASE_LENGTH,
                    onClick = { run(DavAction.READ, name) }) {
                    Text(format.format(Date(time)) + " · " + name.substringBeforeLast('.').takeLast(6), translate = false)
                }
            }
            if (versions.size > count) TextButton(onClick = { count += 6 }) { Text("+ ${versions.size - count}", translate = false) }
        }
    }
}
