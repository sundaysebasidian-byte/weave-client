package io.weave.client.subscription.convert

/** `outbounds` of V2Ray and Xray configurations, also as a list of complete configurations. */
internal object XrayReader {
    private val LOCAL = setOf("freedom", "blackhole", "dns", "loopback")

    fun matches(root: Fields): Boolean = root.objects("outbounds").any { it.text("protocol") != null } ||
        root.obj("outbound")?.text("protocol") != null

    fun read(roots: List<Fields>): ConvertedNodes {
        val collector = NodeCollector()
        for (root in roots) {
            val outbounds = root.objects("outbounds").ifEmpty { listOfNotNull(root.obj("outbound")) }
            // Every configuration of such a list has the same tags; its remark is the node's name.
            val remark = root.text("remarks", "remark", "ps")
            outbounds.forEachIndexed { index, outbound ->
                val protocol = outbound.text("protocol")?.lowercase().orEmpty()
                if (protocol in LOCAL) return@forEachIndexed
                val tag = outbound.text("tag")
                val name = if (remark == null) tag ?: "$protocol 节点 ${index + 1}"
                    else if (index == 0 || tag == null || tag == "proxy") remark else "$remark $tag"
                collector.collect(name) {
                    val converted = convert(outbound, protocol, name)
                    // Outbounds that only fragment or bind locally are not needed to reach the server.
                    val via = (outbound.obj("streamSettings")?.obj("sockopt")?.text("dialerProxy")
                        ?: outbound.obj("proxySettings")?.text("tag"))
                        ?.takeIf { next -> remark == null && outbounds.any { it.text("tag") == next && it.text("protocol")?.lowercase() !in LOCAL } }
                    converted.onEach { it["dialer-proxy"] = via }
                }
            }
        }
        return collector.finish("V2Ray 中没有可转换的代理出站")
    }

    private fun convert(outbound: Fields, protocol: String, name: String): List<ProxyNode> {
        val settings = outbound.obj("settings") ?: throw NodeRejected(SkipReason.INCOMPLETE, "$name 缺少 V2Ray settings")
        if (protocol == "wireguard") return listOf(wireGuard(settings, name))
        val type = when (protocol) {
            "shadowsocks", "shadowsocks-2022" -> CoreProtocol.SHADOWSOCKS
            "socks" -> CoreProtocol.SOCKS5
            "http" -> CoreProtocol.HTTP
            "vmess" -> CoreProtocol.VMESS
            "vless" -> CoreProtocol.VLESS
            "trojan" -> CoreProtocol.TROJAN
            "hysteria" -> CoreProtocol.HYSTERIA2
            else -> throw NodeRejected(SkipReason.PROTOCOL, "V2Ray $protocol 出站暂不支持安全转换")
        }
        // Newer Xray also accepts the single server's fields directly inside settings.
        val servers = settings.objects("vnext").ifEmpty { settings.objects("servers") }
            .ifEmpty { listOf(settings).filter { it.text("address") != null } }
        if (servers.isEmpty()) throw NodeRejected(SkipReason.INCOMPLETE, "$name 缺少服务器列表")
        // Xray balances over several servers or users. As separate nodes none of them is lost.
        val pairs = servers.flatMap { server -> server.objects("users").ifEmpty { listOf(server) }.map { server to it } }
        return pairs.mapIndexed { index, (server, user) ->
            val label = if (pairs.size == 1) name else "$name ${index + 1}"
            node(label, type, server, user, outbound)
        }
    }

    private fun node(name: String, type: CoreProtocol, server: Fields, user: Fields, outbound: Fields) =
        ProxyNode(name, type).apply {
            endpoint(server.text("address"), server.int("port"))
            val stream = outbound.obj("streamSettings").orEmpty()
            when (type) {
                CoreProtocol.VMESS -> {
                    require("uuid", user.text("id"), "$name 缺少 UUID")
                    this["alterId"] = user.int("alterId") ?: 0
                    this["cipher"] = vmessCipher(user.text("security"))
                    val experiments = user.text("experiments").orEmpty()
                    if ("AuthenticatedLength" in experiments) this["authenticated-length"] = true
                }
                CoreProtocol.VLESS -> {
                    require("uuid", user.text("id"), "$name 缺少 UUID")
                    this["encryption"] = user.text("encryption")?.takeUnless(TlsSettings::isOff)
                    this["flow"] = flow(user.text("flow"))
                }
                CoreProtocol.TROJAN -> require("password", server.text("password") ?: user.text("password"), "$name 缺少密码")
                CoreProtocol.SHADOWSOCKS -> {
                    Shadowsocks.credentials(this, server.text("method"), server.text("password"))
                    if (server.flag("uot")) {
                        this["udp-over-tcp"] = true
                        this["udp-over-tcp-version"] = server.int("UoTVersion", "uotVersion") ?: 2
                    }
                }
                CoreProtocol.HYSTERIA2 -> {
                    val options = stream.obj("hysteriaSettings").orEmpty()
                    if ((options.int("version") ?: 2) != 2) reject(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
                    this["password"] = options.text("auth")
                    this["up"] = options.text("up")
                    this["down"] = options.text("down")
                }
                else -> {
                    this["username"] = user.text("user")
                    this["password"] = user.text("pass")
                }
            }
            tls(stream)?.applyTo(this)
            if (type == CoreProtocol.HYSTERIA2) return@apply
            transport(stream, this).applyTo(this)
        }

    /** Also used for the download half of XHTTP, which carries its own stream settings. */
    fun tls(stream: Fields): TlsSettings? {
        val security = stream.text("security")?.lowercase()
        if (TlsSettings.isOff(security)) return null
        val isReality = security == "reality"
        val settings = stream.obj(if (isReality) "realitySettings" else "tlsSettings") ?: stream.obj("xtlsSettings").orEmpty()
        if (security !in setOf("tls", "xtls", "reality")) throw NodeRejected(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
        val insecure = settings.flag("allowInsecure")
        if (!insecure && settings.objects("certificates").any { it.text("usage")?.startsWith("verify") == true }) {
            throw NodeRejected(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
        }
        return TlsSettings(
            serverName = settings.text("serverName"),
            alpn = settings.strings("alpn"),
            insecure = insecure,
            clientFingerprint = settings.text("fingerprint"),
            certificatePin = settings.strings("pinnedPeerCertSha256").firstOrNull(),
            // Recent releases call the public key "password" on the client side.
            reality = if (isReality) TlsSettings.Reality(settings.text("publicKey", "password").orEmpty(), settings.text("shortId")) else null,
            ech = settings.text("echConfigList"),
        )
    }

    private fun transport(stream: Fields, node: ProxyNode): Transport {
        val tcp = (stream.obj("tcpSettings") ?: stream.obj("rawSettings"))?.obj("header")
        val kind = Transport.kindOf(stream.text("network", "method"), tcp?.text("type"))
        val settings = when (kind) {
            Transport.Kind.TCP -> return Transport.TCP
            Transport.Kind.HTTP -> tcp?.obj("request")
            Transport.Kind.H2 -> stream.obj("httpSettings")
            Transport.Kind.WEBSOCKET -> stream.obj("wsSettings")
            Transport.Kind.HTTP_UPGRADE -> stream.obj("httpupgradeSettings")
            Transport.Kind.GRPC -> stream.obj("grpcSettings")
            Transport.Kind.XHTTP -> stream.obj("xhttpSettings") ?: stream.obj("splithttpSettings")
            Transport.Kind.KCP -> stream.obj("kcpSettings")
            Transport.Kind.QUIC, Transport.Kind.UNKNOWN -> null
        }.orEmpty()
        return Transport(
            kind, path = settings.text("path") ?: settings.strings("path").joinToString(","), hosts = settings.strings("host"),
            headers = settings.obj("headers")?.headers().orEmpty(),
            serviceName = settings.text("serviceName"), method = settings.text("method"),
            earlyData = settings.int("maxEarlyData"), earlyDataHeader = settings.text("earlyDataHeaderName"),
            seed = settings.text("seed"), header = settings.obj("header")?.text("type"),
            xhttp = if (kind != Transport.Kind.XHTTP) emptyMap()
                else XhttpOptions.read(settings + settings.obj("extra").orEmpty(), node),
        )
    }

    private fun wireGuard(settings: Fields, name: String) = WireGuard.node(name, WireGuard.Settings(
        privateKey = settings.text("secretKey").orEmpty(),
        addresses = settings.strings("address"),
        peers = settings.objects("peers").map { peer ->
            val (host, port) = ShareLink.splitAuthority(peer.text("endpoint").orEmpty())
            WireGuard.Peer(host, port?.toIntOrNull(), peer.text("publicKey"), peer.text("preSharedKey"),
                WireGuard.reserved(settings["reserved"]), peer.strings("allowedIPs"), peer.int("keepAlive"))
        },
        mtu = settings.int("mtu"),
    ))
}
