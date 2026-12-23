package io.weave.client.subscription.convert

/** `outbounds` and `endpoints` of a sing-box configuration, including the fields of older releases. */
internal object SingBoxReader {
    /** Routing helpers without a server of their own. */
    private val LOCAL = setOf("direct", "block", "dns", "selector", "urltest", "fallback", "group")

    fun matches(root: Fields): Boolean =
        (root.objects("outbounds") + root.objects("endpoints")).any { it.text("type") != null }

    fun read(root: Fields): ConvertedNodes {
        val outbounds = root.objects("outbounds") + root.objects("endpoints")
        val byTag = outbounds.mapNotNull { row -> row.text("tag")?.let { it to row } }.toMap()
        val collector = NodeCollector()
        outbounds.forEachIndexed { index, outbound ->
            val type = outbound.text("type")?.lowercase().orEmpty()
            // A ShadowTLS outbound is the outer layer of the node that dials through it.
            if (type in LOCAL || type == "shadowtls") return@forEachIndexed
            val name = outbound.text("tag") ?: "$type 节点 ${index + 1}"
            collector.collect(name) {
                val node = convert(outbound, type, name, byTag)
                // Going through a group or a local outbound is routing, which stays with the user.
                node["dialer-proxy"] = outbound.text("detour")
                    ?.takeIf { next -> byTag[next]?.text("type")?.lowercase().let { it != null && it !in LOCAL && it != "shadowtls" } }
                listOf(node)
            }
        }
        return collector.finish("sing-box 中没有可转换的代理出站")
    }

    private fun convert(row: Fields, type: String, name: String, byTag: Map<String, Fields>): ProxyNode {
        if (type == "wireguard") return wireGuard(row, name)
        if (type == "tailscale") return tailscale(row, name)
        val protocol = when (type) {
            "shadowsocks" -> CoreProtocol.SHADOWSOCKS
            "shadowsocksr" -> CoreProtocol.SHADOWSOCKS_R
            "vmess" -> CoreProtocol.VMESS
            "vless" -> CoreProtocol.VLESS
            "trojan" -> CoreProtocol.TROJAN
            "anytls" -> CoreProtocol.ANYTLS
            "hysteria" -> CoreProtocol.HYSTERIA
            "hysteria2" -> CoreProtocol.HYSTERIA2
            "tuic" -> CoreProtocol.TUIC
            "socks" -> CoreProtocol.SOCKS5
            "http" -> CoreProtocol.HTTP
            "ssh" -> CoreProtocol.SSH
            else -> throw NodeRejected(SkipReason.PROTOCOL, "sing-box $type 出站暂不支持安全转换")
        }
        return ProxyNode(name, protocol).apply {
            fun required(key: String, field: String = key) =
                require(key, row.text(field), "JSON 出站缺少必要的认证字段，未导入任何节点")
            val outer = row.text("detour")?.let(byTag::get)?.takeIf { it.text("type") == "shadowtls" }
            if (outer != null && protocol != CoreProtocol.SHADOWSOCKS) reject(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
            val hopping = row.strings("server_ports").map { it.replace(':', '-') }
            endpoint((outer ?: row).text("server"), (outer ?: row).int("server_port") ?: hopping.firstOrNull()?.substringBefore('-')?.toIntOrNull())
            when (protocol) {
                CoreProtocol.SHADOWSOCKS -> {
                    required("password")
                    Shadowsocks.credentials(this, row.text("method"), row.text("password"))
                    row.text("plugin")?.let { Shadowsocks.plugin(this, it, row.text("plugin_opts").orEmpty()) }
                    outer?.let { Shadowsocks.shadowTls(this, tls(it, this)?.serverName ?: it.text("server"), it.text("password"), it.int("version"), tls(it, this)) }
                    if (row.flag("udp_over_tcp") || row.obj("udp_over_tcp")?.flag("enabled") == true) {
                        this["udp-over-tcp"] = true
                        this["udp-over-tcp-version"] = row.obj("udp_over_tcp")?.int("version") ?: 2
                    }
                }
                CoreProtocol.SHADOWSOCKS_R -> {
                    required("password")
                    this["cipher"] = Shadowsocks.cipher(row.text("method").orEmpty())
                    this["obfs"] = row.text("obfs") ?: "plain"
                    this["protocol"] = row.text("protocol") ?: "origin"
                    this["obfs-param"] = row.text("obfs_param")
                    this["protocol-param"] = row.text("protocol_param")
                }
                CoreProtocol.VMESS -> {
                    required("uuid")
                    this["alterId"] = row.int("alter_id") ?: 0
                    this["cipher"] = vmessCipher(row.text("security"))
                    if (row.flag("global_padding")) this["global-padding"] = true
                    if (row.flag("authenticated_length")) this["authenticated-length"] = true
                    packetEncoding(row.text("packet_encoding"))
                }
                CoreProtocol.VLESS -> {
                    required("uuid")
                    this["flow"] = flow(row.text("flow"))
                    packetEncoding(row.text("packet_encoding"))
                }
                CoreProtocol.TROJAN, CoreProtocol.ANYTLS -> required("password")
                CoreProtocol.HYSTERIA -> {
                    this["auth-str"] = row.text("auth_str")
                    this["auth"] = row.text("auth")
                    this["obfs"] = row.text("obfs")
                    this["up"] = row.text("up", "up_mbps") ?: Hysteria.DEFAULT_UP
                    this["down"] = row.text("down", "down_mbps") ?: Hysteria.DEFAULT_DOWN
                    this["recv-window-conn"] = row.int("recv_window_conn")
                    this["recv-window"] = row.int("recv_window")
                    if (row.flag("disable_mtu_discovery")) this["disable-mtu-discovery"] = true
                }
                CoreProtocol.HYSTERIA2 -> {
                    required("password")
                    row.obj("obfs")?.let { Hysteria.obfs(this, it.text("type"), it.text("password")) }
                    this["up"] = row.text("up_mbps")
                    this["down"] = row.text("down_mbps")
                }
                CoreProtocol.TUIC -> {
                    required("uuid")
                    required("password")
                    this["congestion-controller"] = row.text("congestion_control")
                    this["udp-relay-mode"] = row.text("udp_relay_mode")
                    if (row.flag("udp_over_stream")) this["udp-over-stream"] = true
                    if (row.flag("zero_rtt_handshake")) this["reduce-rtt"] = true
                    if (row.obj("tls")?.flag("disable_sni") == true) this["disable-sni"] = true
                }
                CoreProtocol.SOCKS5, CoreProtocol.HTTP -> {
                    if (protocol == CoreProtocol.SOCKS5 && row.text("version")?.startsWith("4") == true) {
                        reject(SkipReason.PROTOCOL, "sing-box $type 出站暂不支持安全转换")
                    }
                    this["username"] = row.text("username")
                    this["password"] = row.text("password")
                    if (protocol == CoreProtocol.HTTP) this["headers"] = row.obj("headers")?.headers()
                }
                CoreProtocol.SSH -> {
                    this["username"] = row.text("user") ?: "root"
                    this["password"] = row.text("password")
                    this["private-key"] = pem(row, "private_key")
                    this["private-key-passphrase"] = row.text("private_key_passphrase")
                    this["host-key"] = row.strings("host_key")
                    this["host-key-algorithms"] = row.strings("host_key_algorithms")
                }
                else -> error("Handled above")
            }
            if (hopping.isNotEmpty()) {
                this["ports"] = hopping.joinToString(",")
                this["hop-interval"] = row.text("hop_interval")?.removeSuffix("s")?.toIntOrNull()
            }
            tls(row, this)?.applyTo(this)
            row.obj("transport")?.let { transport(it, row).applyTo(this) }
            multiplex(row.obj("multiplex"))
        }
    }

    /** Reaches the user's own network, and the internet only through an exit node. */
    private fun tailscale(row: Fields, name: String) = ProxyNode(name, CoreProtocol.TAILSCALE).apply {
        // Without a key the core waits for a browser sign-in that Weave cannot show.
        require("auth-key", row.text("auth_key"), "Tailscale 节点缺少 auth key")
        this["control-url"] = row.text("control_url")
        this["hostname"] = row.text("hostname")
        this["exit-node"] = row.text("exit_node")
        if (row.flag("ephemeral")) this["ephemeral"] = true
        if (row.flag("accept_routes")) this["accept-routes"] = true
        if (row.flag("exit_node_allow_lan_access")) this["exit-node-allow-lan-access"] = true
    }

    private fun tls(row: Fields, node: ProxyNode): TlsSettings? {
        val tls = row.obj("tls")?.takeIf { it.flag("enabled") } ?: return null
        // The core can only verify against the public authorities, so these nodes could never connect.
        if (!tls.flag("insecure") && (tls["certificate"] != null || tls["certificate_public_key_sha256"] != null)) {
            node.reject(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
        }
        val reality = tls.obj("reality")?.takeUnless { it.text("enabled") == "false" }
        val utls = tls.obj("utls")?.takeUnless { it.text("enabled") == "false" }
        val ech = tls.obj("ech")?.takeIf { it.flag("enabled") }
        return TlsSettings(
            serverName = tls.text("server_name"),
            alpn = tls.strings("alpn"),
            insecure = tls.flag("insecure"),
            clientFingerprint = utls?.let { it.text("fingerprint") ?: TlsSettings.DEFAULT_BROWSER },
            reality = reality?.let { TlsSettings.Reality(it.text("public_key").orEmpty(), it.text("short_id")) },
            ech = ech?.let { pem(it, "config")?.lines()?.filterNot { line -> "-----" in line }?.joinToString("")?.ifEmpty { null } ?: "+" },
            clientCertificate = pem(tls, "client_certificate"),
            clientKey = pem(tls, "client_key"),
        )
    }

    /** A PEM block is written either as one string or as a list of its lines. */
    private fun pem(row: Fields, key: String): String? = when (val value = row[key]) {
        is List<*> -> value.joinToString("\n").takeIf(String::isNotBlank)
        else -> row.text(key)
    }

    private fun transport(settings: Fields, row: Fields): Transport {
        val tls = row.obj("tls")?.flag("enabled") == true
        val name = settings.text("type")
        // sing-box speaks HTTP/2 over TLS and HTTP/1.1 without it under the same name.
        val kind = if (name == "http" && !tls) Transport.Kind.HTTP else Transport.kindOf(name)
        return Transport(
            kind, path = settings.text("path"), hosts = settings.strings("host"),
            headers = settings.obj("headers")?.headers().orEmpty(),
            serviceName = settings.text("service_name"), method = settings.text("method"),
            earlyData = settings.int("max_early_data"), earlyDataHeader = settings.text("early_data_header_name"),
        )
    }

    private fun ProxyNode.multiplex(settings: Fields?) {
        if (settings?.flag("enabled") != true) return
        this["smux"] = mapOf(
            "enabled" to true,
            "protocol" to (settings.text("protocol") ?: "h2mux"),
            "max-connections" to settings.int("max_connections"),
            "min-streams" to settings.int("min_streams"),
            "max-streams" to settings.int("max_streams"),
            "padding" to settings.flag("padding").takeIf { it },
            "brutal-opts" to settings.obj("brutal")?.takeIf { it.flag("enabled") }?.let {
                mapOf("enabled" to true, "up" to it.text("up_mbps"), "down" to it.text("down_mbps"))
            },
        )
    }

    private fun wireGuard(row: Fields, name: String): ProxyNode {
        // Since 1.11 WireGuard is an endpoint with peers[].address; before that an outbound.
        val rows = row.objects("peers").ifEmpty { listOf(row) }
        return WireGuard.node(name, WireGuard.Settings(
            privateKey = row.text("private_key").orEmpty(),
            addresses = row.strings("address", "local_address"),
            peers = rows.map { peer ->
                WireGuard.Peer(
                    server = peer.text("address").takeIf { peer !== row } ?: peer.text("server"),
                    port = peer.int("port", "server_port"),
                    publicKey = peer.text("public_key", "peer_public_key") ?: row.text("peer_public_key"),
                    presharedKey = peer.text("pre_shared_key") ?: row.text("pre_shared_key"),
                    reserved = WireGuard.reserved(peer["reserved"] ?: row["reserved"]),
                    allowed = peer.strings("allowed_ips"),
                    keepAlive = peer.int("persistent_keepalive_interval"),
                )
            },
            mtu = row.int("mtu"),
        ))
    }
}
