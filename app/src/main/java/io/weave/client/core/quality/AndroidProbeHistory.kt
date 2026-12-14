package io.weave.client.core.quality

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class ProbeTransport { ALL, WIFI, MOBILE }

internal object AndroidProbeHistory {
    fun transport(context: Context): ProbeTransport {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return ProbeTransport.ALL
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return ProbeTransport.ALL
        val wifi = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        val mobile = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        return when {
            wifi && !mobile -> ProbeTransport.WIFI
            mobile && !wifi -> ProbeTransport.MOBILE
            else -> ProbeTransport.ALL
        }
    }

    @Volatile private var instance: ProbeHistory? = null

    fun archive(context: Context): ProbeHistory = instance ?: synchronized(this) {
        instance ?: ProbeHistory(File(context.applicationContext.noBackupFilesDir, "manual-probe-history-v1"))
            .also { instance = it }
    }

    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
    fun today() = LocalDate.now().toEpochDay()
}
