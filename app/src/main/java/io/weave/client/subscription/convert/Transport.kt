package io.weave.client.subscription.convert

/** How a node's stream is carried. The only code that writes `network` and the `*-opts` maps. */
internal class Transport(
    val kind: Kind,
    val path: String? = null,
    val hosts: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val serviceName: String? = null,
    val method: String? = null,
    val earlyData: Int? = null,
    val earlyDataHeader: String? = null,
    /** mKCP. */
    val seed: String? = null,
    val header: String? = null,
    /** Complete core `xhttp-opts` besides path and host, see [XhttpOptions]. */
    val xhttp: Map<String, Any?> = emptyMap(),
) {
    enum class Kind { TCP, HTTP, H2, WEBSOCKET, HTTP_UPGRADE, GRPC, XHTTP, KCP, QUIC, UNKNOWN }

    /** Call after TLS: hosts fall back to the TLS server name, as in Xray. */
    fun applyTo(node: ProxyNode) {
        if (kind !in node.protocol.transports) node.reject(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
        val serverName = node.protocol.serverNameKey?.let(node::get) as String?
        when (kind) {
            Kind.TCP -> Unit
            Kind.HTTP -> {
                node["network"] = "http"
                node["http-opts"] = mapOf(
                    "method" to method,
                    "path" to (path?.split(',')?.map(String::trim) ?: listOf("/")),
                    "headers" to (headers - "Host").mapValues { listOf(it.value) } + ("Host" to allHosts()),
                )
            }
            Kind.H2 -> {
                node["network"] = "h2"
                // The core would otherwise announce www.example.com.
                val names = allHosts().ifEmpty { listOfNotNull(serverName ?: node["server"] as String?) }
                node["h2-opts"] = mapOf("host" to names, "path" to (path ?: "/"))
            }
            Kind.WEBSOCKET, Kind.HTTP_UPGRADE -> {
                val upgrade = kind == Kind.HTTP_UPGRADE
                node["network"] = "ws"
                val host = hostList().firstOrNull() ?: serverName
                node["ws-opts"] = buildMap {
                    put("path", path)
                    put("headers", headers - "Host" + ("Host" to host))
                    if (upgrade) {
                        put("v2ray-http-upgrade", true)
                        if (earlyData != null) put("v2ray-http-upgrade-fast-open", true)
                    } else if (earlyData != null && earlyData > 0) {
                        put("max-early-data", earlyData)
                        put("early-data-header-name", earlyDataHeader)
                    }
                }
            }
            Kind.GRPC -> {
                node["network"] = "grpc"
                node["grpc-opts"] = mapOf("grpc-service-name" to serviceName)
            }
            Kind.XHTTP -> {
                node["network"] = "xhttp"
                node["xhttp-opts"] = mapOf("path" to path, "host" to hostList().firstOrNull(), "headers" to headers - "Host") + xhttp
            }
            Kind.KCP -> {
                node["network"] = "kcp"
                node["mkcp-opts"] = mapOf("seed" to seed, "header" to header?.takeUnless { it == "none" })
            }
            Kind.QUIC, Kind.UNKNOWN -> error("Not in any protocol's transports")
        }
    }

    private fun hostList(): List<String> = hosts.ifEmpty { listOfNotNull(headers["Host"]) }

    /** Only the two HTTP transports pick one of several names, which links separate with commas. */
    private fun allHosts(): List<String> = hostList().flatMap { it.split(',') }.map(String::trim).filter(String::isNotEmpty)

    companion object {
        val TCP = Transport(Kind.TCP)

        /** Names used by links, V2Ray, Xray and sing-box for the same transports. */
        fun kindOf(name: String?, header: String? = null): Kind = when (name?.trim()?.lowercase().orEmpty()) {
            "", "tcp", "raw", "none" -> if (header.equals("http", true)) Kind.HTTP else Kind.TCP
            "http", "h2" -> Kind.H2
            "ws", "websocket" -> Kind.WEBSOCKET
            "httpupgrade" -> Kind.HTTP_UPGRADE
            "grpc", "gun" -> Kind.GRPC
            "xhttp", "splithttp" -> Kind.XHTTP
            "kcp", "mkcp" -> Kind.KCP
            "quic" -> Kind.QUIC
            else -> Kind.UNKNOWN
        }
    }
}
