package io.weave.client.subscription

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/** A host-generated local HTTP proxy QR is node data, not a URL to fetch.
 * Ordinary HTTP subscriptions stay rejected, including those on the same LAN. */
internal object WeaveShareQr {
    private val owner = Regex("weave-[A-Za-z0-9]{4}:[A-Za-z0-9]{16}([A-Za-z0-9]{8})?")
    private val guest = Regex("weavepeer-[0-9a-f]{32}-[0-9]{1,16}-[0-9]{1,8}:[A-Za-z0-9]{24}")

    fun isInlineHttp(uri: URI): Boolean {
        if (!uri.scheme.equals("http", true) || uri.rawFragment != "Weave%20Share" ||
            !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null) return false
        val auth = uri.rawUserInfo ?: return false
        if (!(uri.port == 7890 && owner.matches(auth) || uri.port == 7891 && guest.matches(auth))) return false
        val host = uri.host?.removeSurrounding("[", "]") ?: return false
        if (':' in host) {
            if (!host.all { it == ':' || it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return false
            // Only a numeric IPv6 literal is passed here; a host name never triggers resolution.
            val ip = runCatching { InetAddress.getByName(host) }.getOrNull()
            return ip is Inet6Address && ip.address[0].toInt() and 0xfe == 0xfc
        }
        val octets = host.split('.')
        if (octets.size != 4 || octets.any { it.length !in 1..3 || it.any { c -> c !in '0'..'9' } ||
                it.toInt() > 255 || it.toInt().toString() != it }) return false
        val a = octets[0].toInt()
        val b = octets[1].toInt()
        return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 169 && b == 254
    }
}
