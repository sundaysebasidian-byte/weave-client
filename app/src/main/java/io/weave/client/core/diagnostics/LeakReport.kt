package io.weave.client.core.diagnostics

import androidx.compose.runtime.Immutable
import java.net.InetAddress

internal enum class LeakVerdict { LEAK, NOTICE, UNKNOWN, SAFE }

/** One conclusion of the leak test. The names are also the keys of the texts in leak.xml. */
internal enum class LeakFinding(val verdict: LeakVerdict) {
    TUNNEL_ALL(LeakVerdict.SAFE),
    /** One address family goes through the tunnel, the other cannot leave at all. */
    TUNNEL_ONE_FAMILY(LeakVerdict.SAFE),
    TUNNEL_BYPASSED(LeakVerdict.LEAK),
    ADDRESS_HIDDEN(LeakVerdict.SAFE),
    ADDRESS_VISIBLE(LeakVerdict.LEAK),
    ADDRESS_UNKNOWN(LeakVerdict.UNKNOWN),
    DNS_CAPTURED(LeakVerdict.SAFE),
    DNS_SILENT(LeakVerdict.UNKNOWN),
    RESOLVER_BLIND(LeakVerdict.SAFE),
    RESOLVER_SEES_ADDRESS(LeakVerdict.LEAK),
    RESOLVER_UNKNOWN(LeakVerdict.UNKNOWN),
    DOT_BLOCKED(LeakVerdict.SAFE),
    DOT_OPEN(LeakVerdict.NOTICE),
    DOT_UNKNOWN(LeakVerdict.UNKNOWN),
    STUN_SILENT(LeakVerdict.SAFE),
    STUN_EXIT(LeakVerdict.SAFE),
    STUN_REAL(LeakVerdict.LEAK),
    STUN_OTHER(LeakVerdict.NOTICE),
    STUN_UNKNOWN(LeakVerdict.UNKNOWN),
    CERTIFICATES_CLEAN(LeakVerdict.SAFE),
    CERTIFICATES_ADDED(LeakVerdict.NOTICE),
}

/** [evidence] is shown as measured: addresses or names, never translated. */
@Immutable
internal data class LeakResult(val finding: LeakFinding, val evidence: String = "")

/** Where a packet to the Internet would leave, read from the source address the system picked. */
internal enum class LeakPath { TUNNEL, OUTSIDE, NONE }

/** What the test measured. Null means that the measurement itself failed. */
internal data class LeakEvidence(
    val ipv4: LeakPath,
    val ipv6: LeakPath,
    val exits: Set<String>,
    val own: Set<String>,
    val plainDnsAnswered: Boolean,
    /** TXT records of a name whose server reports who asked. */
    val resolver: List<String>,
    val dotOpen: Boolean?,
    val stun: String?,
    val addedCertificates: List<String>?,
)

@Immutable
internal data class LeakReport(val generatedAtEpochMillis: Long, val results: List<LeakResult>) {
    val leaks: Int get() = results.count { it.finding.verdict == LeakVerdict.LEAK }
    val notices: Int get() = results.count { it.finding.verdict == LeakVerdict.NOTICE }
    val confirmed: Int get() = results.count { it.finding.verdict == LeakVerdict.SAFE }

    companion object {
        fun of(evidence: LeakEvidence, now: Long = System.currentTimeMillis()) =
            LeakReport(now, judge(evidence).sortedBy { it.finding.verdict })

        private fun judge(e: LeakEvidence): List<LeakResult> = buildList {
            val outside = listOfNotNull("IPv4".takeIf { e.ipv4 == LeakPath.OUTSIDE }, "IPv6".takeIf { e.ipv6 == LeakPath.OUTSIDE })
            val inside = listOfNotNull("IPv4".takeIf { e.ipv4 == LeakPath.TUNNEL }, "IPv6".takeIf { e.ipv6 == LeakPath.TUNNEL })
            add(when {
                outside.isNotEmpty() -> LeakResult(LeakFinding.TUNNEL_BYPASSED, outside.joinToString(" · "))
                inside.size == 2 -> LeakResult(LeakFinding.TUNNEL_ALL)
                else -> LeakResult(LeakFinding.TUNNEL_ONE_FAMILY, inside.joinToString())
            })

            val seen = e.exits.filter { it in e.own }
            add(when {
                seen.isNotEmpty() -> LeakResult(LeakFinding.ADDRESS_VISIBLE, seen.joinToString("\n"))
                e.exits.isEmpty() || e.own.isEmpty() -> LeakResult(LeakFinding.ADDRESS_UNKNOWN, e.exits.joinToString("\n"))
                else -> LeakResult(LeakFinding.ADDRESS_HIDDEN, e.exits.joinToString("\n"))
            })

            add(LeakResult(if (e.plainDnsAnswered) LeakFinding.DNS_CAPTURED else LeakFinding.DNS_SILENT))

            val (subnets, resolvers) = e.resolver.partition { it.startsWith(SUBNET) }
            val networks = subnets.map { it.removePrefix(SUBNET).trim() }
            val exposed = resolvers.filter { it in e.own } + networks.filter { net -> e.own.any { inNetwork(it, net) } }
            add(when {
                exposed.isNotEmpty() -> LeakResult(LeakFinding.RESOLVER_SEES_ADDRESS, exposed.joinToString("\n"))
                resolvers.isEmpty() || e.own.isEmpty() -> LeakResult(LeakFinding.RESOLVER_UNKNOWN, resolvers.joinToString("\n"))
                else -> LeakResult(LeakFinding.RESOLVER_BLIND, resolvers.joinToString("\n"))
            })

            // Without a working exit, silence says nothing about blocking.
            val online = e.exits.isNotEmpty()
            add(LeakResult(when {
                e.dotOpen == true -> LeakFinding.DOT_OPEN
                e.dotOpen == false && online -> LeakFinding.DOT_BLOCKED
                else -> LeakFinding.DOT_UNKNOWN
            }))
            add(when (e.stun) {
                null -> LeakResult(if (online) LeakFinding.STUN_SILENT else LeakFinding.STUN_UNKNOWN)
                in e.own -> LeakResult(LeakFinding.STUN_REAL, e.stun)
                in e.exits -> LeakResult(LeakFinding.STUN_EXIT, e.stun)
                else -> LeakResult(LeakFinding.STUN_OTHER, e.stun)
            })
            e.addedCertificates?.let {
                add(if (it.isEmpty()) LeakResult(LeakFinding.CERTIFICATES_CLEAN)
                    else LeakResult(LeakFinding.CERTIFICATES_ADDED, it.joinToString("\n")))
            }
        }

        private const val SUBNET = "edns0-client-subnet "

        /** [network] is written like 192.0.2.0/24. Both come from numbers only, so nothing is looked up. */
        fun inNetwork(address: String, network: String): Boolean {
            val bits = network.substringAfter('/', "").toIntOrNull() ?: return false
            val ip = numeric(address) ?: return false
            val net = numeric(network.substringBefore('/')) ?: return false
            // A /0 is what a resolver sends when it hides the subnet.
            if (ip.size != net.size || bits !in 1..ip.size * 8) return false
            return (0 until bits).all { bit ->
                val mask = 0x80 shr (bit % 8)
                (ip[bit / 8].toInt() and mask) == (net[bit / 8].toInt() and mask)
            }
        }

        private fun numeric(address: String): ByteArray? =
            if (address.isEmpty() || address.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' && it != '.' && it != ':' } ||
                ('.' !in address && ':' !in address)
            ) null
            else runCatching { InetAddress.getByName(address).address }.getOrNull()
    }
}
