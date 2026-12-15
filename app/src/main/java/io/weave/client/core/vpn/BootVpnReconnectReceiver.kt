package io.weave.client.core.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import io.weave.client.data.RuntimeSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** No alarms or polling. Only system broadcasts can request these two distinct recoveries. */
class BootVpnReconnectReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val trigger = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> ResumeTrigger.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> ResumeTrigger.UPDATE
            else -> return
        }
        val result = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                tryResume(app, trigger)
            } finally {
                result.finish()
            }
        }
    }

    internal companion object {
        @Suppress("DEPRECATION") // Android still exposes networks visible to this UID.
        fun tryResume(app: Context, trigger: ResumeTrigger) {
            try {
                val store = RuntimeSettingsStore(app)
                val requested = if (trigger == ResumeTrigger.BOOT) store.canResumeAfterBoot()
                    else store.hasResumableConnection()
                if (!requested || !ConnectionGuard(app).permitsResume(trigger)) return
                val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
                if (manager.allNetworks.any {
                        manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                    }) return
                if (VpnService.prepare(app) == null) {
                    WeaveVpnService.resume(app, trigger)
                }
            } catch (_: IllegalStateException) {
                // Some devices disallow foreground launches at boot. Android settings remain available.
            } catch (_: SecurityException) {
                // VPN consent or the system's permission to launch this service changed.
            }
        }
    }
}
