package io.weave.client.core.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.AtomicFile
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.weave.client.core.diagnostics.LinkTimeline.Transport
import io.weave.client.core.diagnostics.LinkTimeline.Validation
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class LinkHistoryView(
    val loaded: Boolean = false, val enabled: Boolean = false, val entries: List<LinkTimeline.Entry> = emptyList(),
    val loadError: Boolean = false, val unavailable: Boolean = false,
)

/** Main process only. One ordered queue for consent, disk I/O and callback retirement. No polling,
 * location permission, SSID, address, active probe, API request or background tracking. */
internal class ForegroundLinkHistory internal constructor(context: Context) : DefaultLifecycleObserver {
    private val manager by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private val archive by lazy { AtomicFile(File(context.noBackupFilesDir, "local-link-timeline.v1")) }
    private val consent by lazy { AtomicFile(File(context.noBackupFilesDir, "local-link-consent.v1")) }
    private val storage = object : LinkHistoryArchive.Storage {
        override fun hasConsent() = readFile(consent, 32) == "enabled-v1\n"
        override fun setConsent(enabled: Boolean) {
            if (enabled) writeFile(consent, "enabled-v1\n")
            else try {
                eraseFile(consent)
            } catch (_: IOException) {
                // If unlink fails but replacement still works, persist an explicit tombstone.
                writeFile(consent, "disabled-v1\n")
            }
        }
        override fun readHistory() = readFile(archive)
        override fun writeHistory(data: String) = writeFile(archive, data)
        override fun eraseHistory() = eraseFile(archive)
    }
    private val access = LinkHistoryArchive(storage)
    private val states = MutableStateFlow(LinkHistoryView())
    val view = states.asStateFlow()
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)
    init { CoroutineScope(Dispatchers.IO).launch { for (action in queue) action() } }
    private var timeline: LinkTimeline? = null
    private var observer: ConnectivityManager.NetworkCallback? = null
    private var foregroundCount = 0
    private var failed = false

    override fun onStart(owner: LifecycleOwner) { queue.trySend {
        if (++foregroundCount == 1) reload()
    } }
    override fun onStop(owner: LifecycleOwner) { queue.trySend {
        if (--foregroundCount == 0) retire()
    } }

    private fun now() = System.currentTimeMillis() / 60_000
    private fun publish(unavailable: Boolean = false) {
        states.value = LinkHistoryView(true, timeline != null, timeline?.entries().orEmpty(), failed, unavailable)
    }
    private fun retire() {
        val old = observer ?: return
        observer = null
        try { manager?.unregisterNetworkCallback(old) } catch (_: RuntimeException) { /* already retired */ }
    }
    private fun storageFailed() { retire(); timeline = null; failed = true; publish() }
    private fun eraseFile(file: AtomicFile) {
        file.delete()
        // Android may recover AtomicFile's prior backup: verify it is also absent.
        try { file.openRead().use { }; throw IOException("File was not erased") }
        catch (e: FileNotFoundException) { if (file.baseFile.exists()) throw e }
    }
    private fun readFile(file: AtomicFile, maxBytes: Int = 8192): String? = try { file.openRead().use { input ->
        val bytes = ByteArray(maxBytes + 1)
        var n = 0
        while (n < bytes.size) {
            val read = input.read(bytes, n, bytes.size - n)
            if (read < 0) break
            n += read
        }
        if (n == bytes.size) throw IOException("Oversized history")
        String(bytes, 0, n, Charsets.US_ASCII)
    } } catch (e: FileNotFoundException) {
        if (file.baseFile.exists()) throw e
        null
    }
    private fun save(value: LinkTimeline) = storage.writeHistory(value.encode())
    private fun writeFile(file: AtomicFile, encoded: String) {
        val stream = file.startWrite()
        try { stream.write(encoded.toByteArray(Charsets.US_ASCII)); file.finishWrite(stream) }
        catch (e: IOException) { file.failWrite(stream); throw e }
        // finishWrite can log instead of throwing on some Android file-system failures.
        if (readFile(file) != encoded) throw IOException("History write not confirmed")
    }
    private fun reload() {
        retire()
        try {
            timeline = access.load()
            failed = false
            timeline?.let { if (it.prune(now())) save(it) }
            publish()
            register()
        } catch (_: IOException) { storageFailed() }
          catch (_: IllegalArgumentException) { storageFailed() }
          catch (_: SecurityException) { storageFailed() }
    }
    fun setEnabled(enabled: Boolean) { queue.trySend {
        if (!failed && (timeline != null) == enabled) return@trySend
        retire()
        try {
            timeline = null
            val fresh = if (enabled) access.enable() else { access.disable(); null }
            timeline = fresh; failed = false; publish(); register()
        } catch (_: IOException) { storageFailed() } catch (_: SecurityException) { storageFailed() }
    } }
    fun clear() { queue.trySend {
        if (timeline != null) try {
            val fresh = LinkTimeline()
            save(fresh); timeline = fresh; publish(states.value.unavailable)
        } catch (_: IOException) { storageFailed() } catch (_: SecurityException) { storageFailed() }
    } }
    fun refresh() { queue.trySend {
        if (foregroundCount > 0) {
            val journal = timeline ?: return@trySend
            try {
                if (journal.prune(now())) { save(journal); publish(states.value.unavailable) }
                if (observer != null) manager?.let(::observe)
            } catch (_: IOException) { storageFailed() } catch (_: SecurityException) { storageFailed() }
        }
    } }
    fun retry() { queue.trySend { reload() } }
    private fun register() {
        if (timeline == null || foregroundCount == 0 || observer != null) return
        val cm = manager ?: return publish(true)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private val pending = AtomicBoolean(false)
            private fun invalidate() {
                if (pending.compareAndSet(false, true)) queue.trySend {
                    pending.set(false)
                    if (observer === this) observe(cm)
                }
            }
            override fun onAvailable(network: Network) = invalidate()
            override fun onLost(network: Network) = invalidate()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = invalidate()
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
            observer = callback
            observe(cm)
        } catch (_: RuntimeException) { retire(); publish(true) }
    }
    private fun observe(cm: ConnectivityManager) {
        val journal = timeline ?: return
        try {
            val net = cm.activeNetwork
            val caps = net?.let { cm.getNetworkCapabilities(it) }
            if (cm.activeNetwork != net || net != null && caps == null) return publish(true)
            val transport = if (caps == null) Transport.NO_DEFAULT else LinkTimeline.transport(
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            )
            val validation = when (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                true -> Validation.YES; false -> Validation.NO; null -> Validation.UNKNOWN
            }
            if (journal.observe(now(), transport, validation)) { save(journal); publish() }
            else if (states.value.unavailable) publish()
        } catch (_: IOException) { storageFailed() } catch (_: RuntimeException) { publish(true) }
    }
    companion object {
        @Volatile private var instance: ForegroundLinkHistory? = null
        fun from(context: Context): ForegroundLinkHistory = instance ?: synchronized(this) {
            instance ?: ForegroundLinkHistory(context.applicationContext).also { instance = it }
        }
    }
}
