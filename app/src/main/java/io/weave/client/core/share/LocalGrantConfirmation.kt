package io.weave.client.core.share

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import io.weave.client.core.vpn.LanProxyAddresses
import io.weave.client.data.LanShareGrant
import io.weave.client.data.LanShareGrantStore
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** No DNS, Internet destination or system proxy. Only test the displayed grant on this device. */
internal suspend fun confirmLocalGrant(context: Context, host: String, grant: LanShareGrant): Boolean =
    withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 29 || grant.expiresAtMs <= SystemClock.elapsedRealtime() ||
            grant.hotspotAddress?.let { it != host } == true) return@withContext false
        try {
            val address = InetAddresses.parseNumericAddress(host)
            if (!LanProxyAddresses.displayable(address) || NetworkInterface.getByInetAddress(address) == null)
                return@withContext false
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@withContext false
            Socket(Proxy.NO_PROXY).use { socket ->
                socket.soTimeout = 700
                socket.bind(InetSocketAddress(address, 0))
                socket.connect(InetSocketAddress(address, LanShareGrantStore.PORT), 700)
                val server = socket.remoteSocketAddress as InetSocketAddress
                val client = socket.localSocketAddress as InetSocketAddress
                LocalGrantHandshake.verify(socket.getInputStream(), socket.getOutputStream(), {
                    // local -> remote would ask the kernel about our own *client*, not the listener.
                    manager.getConnectionOwnerUid(OsConstants.IPPROTO_TCP, server, client) == Process.myUid()
                }, grant.user, grant.password)
            }
        } catch (_: Exception) {
            // Socket owner unavailable, stale endpoint, reload, or unsupported device: never infer readiness.
            false
        }
    }
