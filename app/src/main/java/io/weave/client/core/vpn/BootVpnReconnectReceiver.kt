package io.weave.client.core.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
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
                val store = RuntimeSettingsStore(app)
                val requested = if (trigger == ResumeTrigger.BOOT) store.canResumeAfterBoot()
                    else store.hasResumableConnection()
                if (requested && ConnectionGuard(app).permitsResume(trigger) && VpnService.prepare(app) == null) {
                    WeaveVpnService.resume(app, trigger)
                }
            } catch (_: IllegalStateException) {
                // Some devices disallow foreground launches at boot. Android settings remain available.
            } catch (_: SecurityException) {
                // VPN consent or the system's permission to launch this service changed.
            } finally {
                result.finish()
            }
        }
    }
}
