package io.weave.client.subscription

import java.net.InetAddress

internal object PublicSubscriptionAddress {
    // Reserved for benchmarking. Only a system DNS answer for an HTTPS name may use it.
    fun isFakeIp(address: InetAddress): Boolean {
        val bytes = address.address
        return bytes.size == 4 && (bytes[0].toInt() and 255) == 198 && bytes[1].toInt() in 18..19
    }

    fun isPublic(address: InetAddress): Boolean = PublicAddressBytes.isPublic(address)
}
