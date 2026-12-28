package io.weave.client.core.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.util.Log
import io.weave.client.data.RuntimeSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// MY_PACKAGE_REPLACED can race both the old network's teardown and the exit record.
// Only wait for readiness within the broadcast. Never repeat a service start.
internal suspend fun awaitUpgradeHandoff(
    requested: () -> Boolean,
    ready: () -> Boolean,
    pause: suspend (Long) -> Unit = { delay(it) },
): Boolean {
    if (!requested()) return false
    for (wait in listOf(350L, 750L, 1_500L)) {
        pause(wait)
        if (!requested()) return false
        if (ready()) return true
    }
    return false
}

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
        suspend fun tryResume(app: Context, trigger: ResumeTrigger): Boolean {
            try {
                val store = RuntimeSettingsStore(app)
                val guard = ConnectionGuard(app)
                val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
                fun ready(): Boolean = guard.permitsResume(trigger) && manager.allNetworks.none {
                    manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                }
                val allowed = when (trigger) {
                    ResumeTrigger.UPDATE -> awaitUpgradeHandoff(store::hasResumableConnection, ::ready)
                    ResumeTrigger.BOOT -> store.canResumeAfterBoot() && ready()
                    ResumeTrigger.RECREATE -> store.hasResumableConnection() && ready()
                }
                if (!allowed || VpnService.prepare(app) != null) return false
                currentCoroutineContext().ensureActive()
                WeaveVpnService.resume(app, trigger)
                return true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                Log.i("ConnectionGuard", "System declined background start")
            } catch (_: SecurityException) {
                Log.i("ConnectionGuard", "VPN or background permission unavailable")
            }
            return false
        }
    }
}
