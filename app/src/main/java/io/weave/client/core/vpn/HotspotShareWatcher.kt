package io.weave.client.core.vpn

import android.content.Context
import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import android.annotation.TargetApi
import java.net.NetworkInterface
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Android 16+: observe only an already enabled system hotspot, never start it or enumerate connected clients. */
@TargetApi(36)
internal class HotspotShareWatcher(context: Context, private val onChange: (HotspotObservation) -> Unit) : AutoCloseable {
    private val manager = context.applicationContext.getSystemService(TetheringManager::class.java)
    private val serial = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private var addressPoll: ScheduledFuture<*>? = null
    private var names: Set<String>? = null
    private var latest: HotspotObservation? = null
    @Volatile private var closed = false
    private var registered = false
    private val callback = object : TetheringManager.TetheringEventCallback {
        override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
            updateInterfaces(interfaces.filter { it.type == TetheringManager.TETHERING_WIFI }.mapTo(mutableSetOf()) { it.getInterface() })
        }
    }
    fun start() {
        try {
            checkNotNull(manager).registerTetheringEventCallback(serial, callback)
            registered = true
        } catch (e: RuntimeException) {
            close()
            throw e
        }
    }
    @Synchronized private fun updateInterfaces(next: Set<String>) {
        if (closed) return
        names = next
        // Android reports interface membership changes. Only a single active Wi-Fi tether can
        // need gateway/ownership polling; ambiguous and disabled states wait for the next callback.
        if (next.singleOrNull()?.isNotBlank() == true) {
            if (addressPoll == null) addressPoll = serial.scheduleWithFixedDelay(::refresh, 2, 5, TimeUnit.SECONDS)
        } else {
            addressPoll?.cancel(false)
            addressPoll = null
        }
        refresh()
    }
    @Synchronized private fun refresh() {
        if (closed) return
        val next = observeHotspotBinding(names ?: return) {
            val inventory = NetworkInterface.getNetworkInterfaces() ?: throw java.net.SocketException("No interface inventory")
            inventory.toList().filter { it.isUp }.associate { it.name to it.inetAddresses.toList() }
        }
        if (latest != next) {
            latest = next
            onChange(next)
        }
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (registered) runCatching { manager?.unregisterTetheringEventCallback(callback) }
        addressPoll?.cancel(false)
        addressPoll = null
        serial.shutdownNow()
    }
}

/** Keep references to API 36 types out of older Android call sites. */
internal fun observeHotspotShare(context: Context, onChange: (HotspotObservation) -> Unit): AutoCloseable? {
    if (Build.VERSION.SDK_INT < 36) {
        onChange(HotspotObservation(HotspotState.UNSUPPORTED))
        return null
    }
    return try {
        HotspotShareWatcher(context, onChange).also { it.start() }
    } catch (_: RuntimeException) {
        onChange(HotspotObservation(HotspotState.UNAVAILABLE))
        null
    }
}
