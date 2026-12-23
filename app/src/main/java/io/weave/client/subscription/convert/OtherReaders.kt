package io.weave.client.subscription.convert

/** SIP008 online configuration: `servers`, or the bare list written by older generators. */
internal object Sip008Reader {
    fun servers(root: Any?): List<Fields>? = when (root) {
        is Map<*, *> -> @Suppress("UNCHECKED_CAST") (root as Fields).objects("servers")
        is List<*> -> @Suppress("UNCHECKED_CAST") (root.filterIsInstance<Map<*, *>>() as List<Fields>)
        else -> null
    }?.takeIf { list -> list.any { it.text("server") != null && it.text("method") != null } }

    fun read(servers: List<Fields>): ConvertedNodes {
        val collector = NodeCollector()
        servers.forEachIndexed { index, row ->
            val name = row.text("remarks", "remark", "name") ?: "ss 节点 ${index + 1}"
            collector.collect(name) {
                listOf(ProxyNode(name, CoreProtocol.SHADOWSOCKS).apply {
                    endpoint(row.text("server"), row.int("server_port", "port"))
                    Shadowsocks.credentials(this, row.text("method"), row.text("password"))
                    row.text("plugin")?.let { Shadowsocks.plugin(this, it, row.text("plugin_opts").orEmpty()) }
                })
            }
        }
        return collector.finish("未识别到受支持的节点或配置")
    }
}

/** The `wg-quick` file every WireGuard provider offers, with the AmneziaWG additions. */
internal object WireGuardConfReader {
    private val INTERFACE = Regex("(?im)^\\s*\\[Interface]\\s*$")
    private val PEER = Regex("(?im)^\\s*\\[Peer]\\s*$")

    fun matches(text: String): Boolean = INTERFACE.containsMatchIn(text) && PEER.containsMatchIn(text)

    fun read(text: String): ConvertedNodes {
        var label: String? = null
        val sections = ArrayList<Pair<Boolean, MutableMap<String, String>>>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#") || line.startsWith(";")) {
                val comment = line.drop(1).trim()
                if (label == null && comment.isNotEmpty()) label = comment.substringAfter("Name =", comment).trim()
                continue
            }
            if (line.startsWith("[")) {
                sections += line.equals("[Interface]", true) to mutableMapOf()
                continue
            }
            val equals = line.indexOf('=')
            if (equals < 1) continue
            val key = line.substring(0, equals).trim().lowercase()
            val value = line.substring(equals + 1).substringBefore(" #").trim()
            // Address, DNS and AllowedIPs may be repeated instead of listed.
            sections.lastOrNull()?.second?.merge(key, value) { old, new -> "$old,$new" }
        }
        val local = sections.firstOrNull { it.first }?.second.orEmpty()
        val peers = sections.filterNot { it.first }.map { (_, peer) ->
            val (host, port) = ShareLink.splitAuthority(peer.text("endpoint").orEmpty())
            WireGuard.Peer(host, port?.toIntOrNull(), peer.text("publickey"), peer.text("presharedkey"),
                WireGuard.reserved(peer["reserved"] ?: local["reserved"]), peer.strings("allowedips"), peer.int("persistentkeepalive"))
        }
        val name = label?.takeIf { it.length <= 60 } ?: "WireGuard"
        return NodeCollector().apply {
            collect(name) {
                listOf(WireGuard.node(name, WireGuard.Settings(
                    local.text("privatekey").orEmpty(), local.strings("address"), peers,
                    local.int("mtu"), local.strings("dns"), WireGuard.amnezia(local),
                )))
            }
        }.finish("未识别到受支持的节点或配置")
    }
}
