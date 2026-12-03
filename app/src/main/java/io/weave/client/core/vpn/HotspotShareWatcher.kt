package io.weave.client.core.vpn

import android.content.Context
import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import android.annotation.TargetApi
import java.net.NetworkInterface
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Android 16+: observe only an already enabled system hotspot, never start it or enumerate connected clients. */
@TargetApi(36)
internal class HotspotShareWatcher(context: Context, private val onChange: (HotspotBinding?) -> Unit) : AutoCloseable {
    private val manager = context.applicationContext.getSystemService(TetheringManager::class.java)
    private val serial = ScheduledThreadPoolExecutor(1)
    private var names = emptySet<String>()
    private var latest: HotspotBinding? = null
    @Volatile private var closed = false
    private var registered = false
    private val callback = object : TetheringManager.TetheringEventCallback {
        override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
            names = interfaces.filter { it.type == TetheringManager.TETHERING_WIFI }.mapTo(mutableSetOf()) { it.getInterface() }
            refresh()
        }
    }
    fun start() {
        try {
            checkNotNull(manager).registerTetheringEventCallback(serial, callback)
            registered = true
            // Some vendors announce the interface before assigning its gateway. Re-read only that named interface.
            serial.scheduleWithFixedDelay(::refresh, 2, 5, TimeUnit.SECONDS)
        } catch (e: RuntimeException) {
            close()
            throw e
        }
    }
    @Synchronized private fun refresh() {
        if (closed) return
        val next = runCatching {
            hotspotBinding(names) { name ->
                NetworkInterface.getByName(name)?.takeIf { it.isUp && !it.isLoopback }
                    ?.inetAddresses?.toList().orEmpty()
            }
        }.getOrNull()
        if (latest != next) {
            latest = next
            onChange(next)
        }
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (registered) runCatching { manager?.unregisterTetheringEventCallback(callback) }
        serial.shutdownNow()
    }
}

/** Keep references to API 36 types out of older Android call sites. */
internal fun observeHotspotShare(context: Context, onChange: (HotspotBinding?) -> Unit): AutoCloseable? =
    if (Build.VERSION.SDK_INT < 36) null else runCatching { HotspotShareWatcher(context, onChange).also { it.start() } }.getOrNull()
