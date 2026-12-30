package io.weave.client.core.diagnostics

import androidx.compose.runtime.Immutable
import io.weave.client.routing.LocalRouteRuleValidator
import java.net.InetAddress

internal enum class LeakVerdict { LEAK, NOTICE, UNKNOWN, SAFE }

/** One conclusion of the leak test. The names are also the keys of the texts in leak.xml. */
internal enum class LeakFinding(val verdict: LeakVerdict) {
    TUNNEL_ALL(LeakVerdict.SAFE),
    /** One address family goes through the tunnel, the other cannot leave at all. */
    TUNNEL_ONE_FAMILY(LeakVerdict.SAFE),
    TUNNEL_UNKNOWN(LeakVerdict.UNKNOWN),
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
                inside.isEmpty() -> LeakResult(LeakFinding.TUNNEL_UNKNOWN)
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
            val own = e.own.mapNotNull(::numeric)
            val resolverAddresses = resolvers.map { it to numeric(it) }
            val resolverSubnets = networks.map { it to subnet(it) }
            val exposed = resolverAddresses.mapNotNull { (text, address) ->
                text.takeIf { address != null && own.any(address::contentEquals) }
            } + resolverSubnets.mapNotNull { (text, network) ->
                text.takeIf { network != null && own.any { contains(it, network) } }
            }
            val malformed = resolverAddresses.any { it.second == null } || resolverSubnets.any { it.second == null }
            add(when {
                exposed.isNotEmpty() -> LeakResult(LeakFinding.RESOLVER_SEES_ADDRESS, exposed.joinToString("\n"))
                resolvers.isEmpty() || own.isEmpty() || malformed -> LeakResult(LeakFinding.RESOLVER_UNKNOWN, resolvers.joinToString("\n"))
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

        /** A resolver-supplied subnet is strictly numeric; no DNS lookup is allowed. */
        fun inNetwork(address: String, network: String): Boolean =
            numeric(address)?.let { ip -> subnet(network)?.let { contains(ip, it) } } ?: false

        private data class ResolverSubnet(val address: ByteArray, val bits: Int)

        private fun subnet(network: String): ResolverSubnet? {
            val slash = network.indexOf('/')
            if (slash <= 0 || slash == network.lastIndex || network.indexOf('/', slash + 1) >= 0) return null
            val prefix = network.substring(slash + 1)
            if (prefix.any { it !in '0'..'9' }) return null
            val bits = prefix.toIntOrNull() ?: return null
            val address = numeric(network.substring(0, slash)) ?: return null
            return ResolverSubnet(address, bits).takeIf { bits in 0..address.size * 8 }
        }

        private fun contains(ip: ByteArray, network: ResolverSubnet): Boolean {
            val net = network.address
            val bits = network.bits
            // A /0 is what a resolver sends when it hides the subnet.
            if (ip.size != net.size || bits == 0) return false
            return (0 until bits).all { bit ->
                val mask = 0x80 shr (bit % 8)
                (ip[bit / 8].toInt() and mask) == (net[bit / 8].toInt() and mask)
            }
        }

        private fun numeric(address: String): ByteArray? {
            if (':' in address) {
                // getByAddress is numeric and preserves the prior mapped-IPv4 family behavior.
                return LocalRouteRuleValidator.parseIpv6Address(address)?.let { InetAddress.getByAddress(it).address }
            }
            val value = LocalRouteRuleValidator.parseIpv4Address(address, address.length) ?: return null
            return byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())
        }
    }
}
