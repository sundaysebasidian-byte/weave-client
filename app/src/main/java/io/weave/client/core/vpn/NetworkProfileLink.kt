package io.weave.client.core.vpn

import android.net.NetworkCapabilities
import io.weave.client.routing.LinkClass

/** Shared by the callback and the runtime so each responds to the same capability signals. */
internal fun NetworkCapabilities.profileLink(): LinkClass = profileLink(
    cellular = hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
    wifi = hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
    unmetered = hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
)

internal fun profileLink(cellular: Boolean, wifi: Boolean, unmetered: Boolean): LinkClass = when {
    cellular -> LinkClass.CELLULAR
    !wifi -> LinkClass.OTHER
    !unmetered -> LinkClass.METERED
    else -> LinkClass.WIFI
}

/** Cellular can be unlimited and Wi-Fi can be billed, so this follows Android's own flag only. */
internal fun NetworkCapabilities.isMetered(): Boolean =
    !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
        !(android.os.Build.VERSION.SDK_INT >= 30 && hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED))
