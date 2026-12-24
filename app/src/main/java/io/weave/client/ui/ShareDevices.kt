package io.weave.client.ui

import io.weave.client.core.diagnostics.SharedDevice
import io.weave.client.core.hotspot.HotspotDevice
import io.weave.client.data.LanShareGrant

/** One line of the share page, however the device gets in. */
internal sealed interface ShareDevice {
    val key: String

    /** A grant, with the addresses now using it. */
    data class Guest(val grant: LanShareGrant, val live: List<SharedDevice>) : ShareDevice {
        override val key get() = "grant.${grant.user}"
    }

    /** Uses the fixed credentials, so only its address tells it apart. */
    data class Known(val live: SharedDevice) : ShareDevice {
        override val key get() = "known.${live.key.listKey}"
    }

    data class Hotspot(val device: HotspotDevice) : ShareDevice {
        override val key get() = "hotspot.${device.mac}"
    }

    data class Blocked(val mac: String) : ShareDevice {
        override val key get() = "blocked.$mac"
    }

    val inUse: Boolean
        get() = when (this) {
            is Guest -> live.isNotEmpty()
            is Known, is Hotspot -> true
            is Blocked -> false
        }
}

/** Devices in use first. A connection whose grant was just revoked is closing and gets no line. */
internal fun shareDevices(
    grants: List<LanShareGrant>, live: List<SharedDevice>, hotspot: List<HotspotDevice>, blocked: List<String>, now: Long,
): List<ShareDevice> {
    val byGrant = live.groupBy { it.key.grantUser }
    val guests = grants.filter { it.expiresAtMs > now }.map { ShareDevice.Guest(it, byGrant[it.user].orEmpty()) }
    val rows = guests + byGrant[null].orEmpty().map(ShareDevice::Known) + hotspot.map(ShareDevice::Hotspot)
    return rows.sortedByDescending { it.inUse } + blocked.map(ShareDevice::Blocked)
}

internal val LanShareGrant.shortId: String get() = "#" + user.substringAfter('-').take(8)
internal val LanShareGrant.title: String get() = label.ifEmpty { shortId }

/** Whole units only, so a list of devices does not tick every second. */
internal fun coarseRemaining(remainingMs: Long): String {
    val minutes = (remainingMs.coerceAtLeast(0) + 59_999) / 60_000
    return when {
        minutes >= 48 * 60 -> "${minutes / 1_440} d"
        minutes >= 60 -> "${minutes / 60} h"
        else -> "$minutes min"
    }
}
