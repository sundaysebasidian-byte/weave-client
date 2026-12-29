package io.weave.client.subscription.convert

import io.weave.client.subscription.BoundedJsonReader
import io.weave.client.subscription.SubscriptionImportException
import io.weave.client.subscription.readSubscriptionQuery

/**
 * Lists of share links, one per line. [CONVERTERS] is the complete list of understood schemes:
 * adding one here makes detection, import, QR codes and the clipboard accept it.
 */
internal object ShareLinkReader {
    private val CONVERTERS: Map<String, (ShareLink) -> List<ProxyNode>> = buildMap {
        fun register(vararg schemes: String, convert: (ShareLink) -> ProxyNode) =
            schemes.forEach { put(it) { link -> listOf(convert(link)) } }
        register("ss", convert = ::shadowsocks)
        register("ssr", convert = ::shadowsocksR)
        register("vmess", convert = ::vmess)
        register("vless", convert = ::vless)
        register("trojan", "trojan-go", convert = ::trojan)
        register("anytls", convert = ::anyTls)
        register("hysteria", "hy", convert = ::hysteria)
        register("hysteria2", "hy2", convert = ::hysteria2)
        register("tuic", convert = ::tuic)
        register("wireguard", "wg", convert = ::wireGuard)
        register("socks", "socks5", "socks5h", convert = ::socks)
        register("http", "https", convert = ::http)
        register("snell", convert = ::snell)
        register("ssh", convert = ::ssh)
        put("mierus", ::mieru)
    }

    /** `https://` alone is far more often a web address than a node. */
    private val LIST_SCHEMES = CONVERTERS.keys - "https"
    private val INNER_LINK = Regex("\\s+(?=(?:${(LIST_SCHEMES - "http").joinToString("|")})://)", RegexOption.IGNORE_CASE)
    private val METADATA = Regex("(?i)(?:STATUS|REMARKS|MAX|EXPIRE|GROUP)=.*")

    fun looksLikeList(text: String): Boolean =
        "://" in text && text.lineSequence().any { ShareLink.schemeOf(it.trim()) in LIST_SCHEMES }

    fun read(text: String): ConvertedNodes {
        val collector = NodeCollector()
        for (raw in text.lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            // Comments, separators and the panel's own status lines are not nodes.
            if (line.isEmpty() || line[0] == '#' || line[0] == ';' || line.startsWith("//") || METADATA.matches(line)) continue
            if (line.indexOf("://") == line.lastIndexOf("://")) collect(line, collector)
            else line.split(INNER_LINK).forEach { collect(it.trim(), collector) }
        }
        return collector.finish("未识别到受支持的节点或配置")
    }

    private fun collect(line: String, collector: NodeCollector) {
        val link = ShareLink.parse(line)
        if (link == null) {
            // Never repeat the text of an unreadable line: it may well contain a password.
            collector.skip(null, NodeRejected(SkipReason.MALFORMED, "节点地址格式无效，未导入任何节点"))
            return
        }
        val convert = CONVERTERS[link.scheme]
        val label = link.label.ifBlank { link.scheme }
        if (convert == null) {
            collector.skip(label, NodeRejected(SkipReason.PROTOCOL, "订阅包含暂不支持的节点协议，未导入任何节点"))
        } else collector.collect(label) {
            val nodes = convert(link)
            // Respect an explicit TCP-only export without enabling UDP on any other protocol.
            if (link.query["udp"] == "0") nodes.filter { it.protocol.udpSwitch }.forEach { it["udp"] = false }
            nodes
        }
    }

    private fun node(link: ShareLink, protocol: CoreProtocol, name: String = link.name, defaultPort: Int? = null) =
        ProxyNode(name, protocol).apply {
            endpoint(link.host, link.port ?: defaultPort.takeIf { link.portText == null })
        }

    private fun shadowsocks(link: ShareLink): ProxyNode {
        val name = link.name
        var host = link.host
        var port = link.portText
        val login: String
        if (link.userInfo != null) {
            login = if (':' in link.userInfo) link.user else decodeBase64Text(link.userInfo) ?: link.user
        } else {
            // The form before SIP002 encodes everything, including the address.
            val decoded = decodeBase64Text(link.body.substringBefore('?').trimEnd('/')).orEmpty()
            val at = decoded.lastIndexOf('@')
            if (at < 0) throw NodeRejected(SkipReason.INCOMPLETE, "$name 缺少加密方式或密码")
            login = decoded.substring(0, at)
            ShareLink.splitAuthority(decoded.substring(at + 1).trimEnd('/')).let { host = it.first; port = it.second }
        }
        val query = link.query
        return ProxyNode(name, CoreProtocol.SHADOWSOCKS).apply {
            endpoint(host, port?.toIntOrNull())
            Shadowsocks.credentials(this, login.substringBefore(':', ""), login.substringAfter(':', ""))
            if (query.flag("uot", "udp-over-tcp")) this["udp-over-tcp"] = true
            query.text("plugin")?.let { Shadowsocks.plugin(this, it) }
            // Shadowrocket puts the same settings into its own Base64 JSON parameter.
            query.text("shadow-tls")?.let { encoded ->
                val options = decodeBase64Text(encoded)?.let(::jsonOrNull)
                    ?: reject(SkipReason.OPTION, UNSUPPORTED_SS_PLUGIN)
                Shadowsocks.shadowTls(this, options.text("host"), options.text("password"), options.int("version"))
            }
        }
    }

    private fun shadowsocksR(link: ShareLink): ProxyNode {
        val decoded = decodeBase64Text(link.body)
            ?: throw NodeRejected(SkipReason.MALFORMED, "SSR 节点参数不是有效 Base64")
        // The address may be IPv6, so the five fixed fields are counted from the end.
        val parts = decoded.substringBefore("/?").substringBefore('?').trimEnd('/').split(':')
        if (parts.size < 6) throw NodeRejected(SkipReason.INCOMPLETE, "SSR 节点字段不完整")
        val fixed = parts.takeLast(5)
        // The format Base64-encodes every query value; keep a plain value written by a lax generator.
        val query = readSubscriptionQuery(decoded.substringAfter('?', ""), { it.lowercase() }) { value ->
            val plain = percentDecode(value, form = true)
            decodeBase64Text(plain.replace(' ', '+')) ?: plain
        }
        return ProxyNode(link.label.ifBlank { query["remarks"].orEmpty() }.ifBlank { "ssr 节点" }, CoreProtocol.SHADOWSOCKS_R).apply {
            endpoint(parts.dropLast(5).joinToString(":"), fixed[0].toIntOrNull())
            this["protocol"] = fixed[1]
            this["cipher"] = Shadowsocks.cipher(fixed[2])
            this["obfs"] = fixed[3]
            this["password"] = decodeBase64Text(fixed[4]) ?: fixed[4]
            this["protocol-param"] = query["protoparam"]
            this["obfs-param"] = query["obfsparam"]
        }
    }

    private fun vmess(link: ShareLink): ProxyNode {
        // v2rayN: Base64 of a JSON object. A JSON body is recognizable even when decoding goes wrong.
        val decoded = if (link.userInfo == null) decodeBase64Text(link.body) else null
        if (decoded != null && decoded.trimStart().startsWith("{")) return vmessJson(link, decoded)
        if (link.userInfo != null) return vmessStandard(link)
        // Shadowrocket: Base64 of cipher:uuid@host:port, options in the query.
        val shadowrocket = decodeBase64Text(link.body.substringBefore('?'))
            ?: throw NodeRejected(SkipReason.MALFORMED, "VMess 节点参数不是有效 Base64 JSON")
        return vmessShadowrocket(link, shadowrocket)
    }

    private fun vmessJson(link: ShareLink, text: String): ProxyNode {
        val json = jsonOrNull(text) ?: throw NodeRejected(SkipReason.MALFORMED, "VMess 节点参数不是有效 Base64 JSON")
        val name = link.label.ifBlank { json.text("ps", "remark").orEmpty() }.ifBlank { "vmess 节点" }
        return ProxyNode(name, CoreProtocol.VMESS).apply {
            endpoint(json.text("add"), json.int("port"))
            vmessUser(json.text("id"), json.int("aid"), json.text("scy", "security"))
            val security = json.text("tls")
            if (!TlsSettings.isOff(security)) TlsSettings(
                serverName = json.text("sni", "peer"),
                alpn = json.strings("alpn"),
                insecure = json.flag("allowInsecure", "insecure", "skip-cert-verify"),
                clientFingerprint = json.text("fp"),
                certificatePin = json.text("pcs"),
                reality = json.text("pbk")?.let { TlsSettings.Reality(it, json.text("sid")) },
            ).applyTo(this)
            // "type" is the header disguise here, and "path" doubles as service name and seed.
            val kind = Transport.kindOf(json.text("net"), json.text("type"))
            Transport(
                kind, path = json.text("path"), hosts = listOfNotNull(json.text("host")), serviceName = json.text("path"),
                seed = json.text("path"), header = json.text("type"),
            ).applyTo(this)
        }
    }

    /** The common VMess/VLESS form, https://github.com/XTLS/Xray-core/discussions/716. */
    private fun vmessStandard(link: ShareLink) = node(link, CoreProtocol.VMESS).apply {
        val (first, second) = link.login()
        // A much older draft put the transport in front: vmess://ws+tls:uuid-0@host:port.
        val old = second?.let { UUID_AND_ALTER_ID.matchEntire(it) }
        vmessUser(old?.groupValues?.get(1) ?: first, old?.groupValues?.get(2)?.toIntOrNull(), link.query.text("encryption"))
        val network = first.takeIf { old != null }
        if (network != null && link.query["type"] == null) {
            if ("+tls" in network) TlsSettings(serverName = link.query.text("tlsservername", "sni")).applyTo(this)
            transport(link.query, Transport.kindOf(network.substringBefore('+'))).applyTo(this)
        } else {
            tls(link.query, required = false)?.applyTo(this)
            transport(link.query).applyTo(this)
        }
        packetEncoding(link.query.text("packetencoding"))
    }

    private fun vmessShadowrocket(link: ShareLink, address: String): ProxyNode {
        val query = link.query
        val at = address.lastIndexOf('@')
        val name = link.label.ifBlank { query.text("remarks", "remark").orEmpty() }.ifBlank { "vmess 节点" }
        val (host, port) = ShareLink.splitAuthority(address.substring(at + 1))
        return ProxyNode(name, CoreProtocol.VMESS).apply {
            endpoint(host, port?.toIntOrNull())
            val login = address.substring(0, maxOf(at, 0))
            vmessUser(login.substringAfter(':'), query.int("alterid", "aid"), login.substringBefore(':', ""))
            if (query.flag("tls")) TlsSettings(
                serverName = query.text("peer", "sni"), insecure = query.flag("allowinsecure"), alpn = query.strings("alpn"),
            ).applyTo(this)
            val kind = when (val obfs = query.text("obfs")) {
                "http" -> Transport.Kind.HTTP
                else -> Transport.kindOf(obfs)
            }
            val parameter = query.text("obfsparam")
            val header = parameter?.takeIf { it.trimStart().startsWith("{") }?.let(::jsonOrNull)?.headers()
            Transport(
                kind, path = query.text("path"), serviceName = query.text("path"), headers = header.orEmpty(),
                hosts = listOfNotNull(parameter.takeIf { header == null }),
            ).applyTo(this)
        }
    }

    private fun vless(link: ShareLink) = node(link, CoreProtocol.VLESS).apply {
        require("uuid", link.login().first, "$name 缺少 UUID")
        this["encryption"] = link.query.text("encryption")?.takeUnless(TlsSettings::isOff)
        this["flow"] = flow(link.query.text("flow"))
        tls(link.query, required = false)?.applyTo(this)
        transport(link.query).applyTo(this)
        packetEncoding(link.query.text("packetencoding"))
    }

    private fun trojan(link: ShareLink) = node(link, CoreProtocol.TROJAN).apply {
        require("password", link.user, "$name 缺少密码")
        tls(link.query, required = true)?.applyTo(this)
        val query = link.query
        // trojan-go writes its Shadowsocks layer as ss;method;password.
        query.text("encryption")?.takeIf { it.startsWith("ss;", true) }?.split(';', limit = 3)?.let { parts ->
            this["ss-opts"] = mapOf("enabled" to true, "method" to parts.getOrNull(1), "password" to parts.getOrNull(2))
        }
        val legacy = query.flag("ws")
        if (legacy) Transport(Transport.Kind.WEBSOCKET, path = query.text("wspath", "path"), hosts = listOfNotNull(query.text("host"))).applyTo(this)
        else transport(query).applyTo(this)
    }

    private fun anyTls(link: ShareLink) = node(link, CoreProtocol.ANYTLS, defaultPort = 443).apply {
        val (first, second) = link.login()
        require("password", second ?: first, "AnyTLS 节点缺少密码")
        tls(link.query, required = true)?.applyTo(this)
    }

    private fun hysteria(link: ShareLink) = ProxyNode(link.name, CoreProtocol.HYSTERIA).apply {
        val query = link.query
        ports(link, query.text("mport"))
        this["auth-str"] = query.text("auth") ?: link.userInfo?.let { link.login().run { second ?: first } }
        this["protocol"] = query.text("protocol")
        // The core has no default for the bandwidth and refuses the node without it.
        this["up"] = query.text("upmbps", "up") ?: Hysteria.DEFAULT_UP
        this["down"] = query.text("downmbps", "down") ?: Hysteria.DEFAULT_DOWN
        // The disguise is called obfs=xplus and its password obfsParam.
        this["obfs"] = query.text("obfsparam", "obfs-password") ?: query.text("obfs")?.takeUnless { it.equals("xplus", true) || TlsSettings.isOff(it) }
        tls(query, required = true)?.applyTo(this)
    }

    private fun hysteria2(link: ShareLink) = ProxyNode(link.name, CoreProtocol.HYSTERIA2).apply {
        val query = link.query
        ports(link, query.text("mport"))
        this["password"] = link.user.ifBlank { query.text("auth", "password").orEmpty() }
        Hysteria.obfs(this, query.text("obfs"), query.text("obfs-password", "obfsparam"))
        this["up"] = query.text("up", "upmbps")
        this["down"] = query.text("down", "downmbps")
        this["hop-interval"] = query.text("hop-interval", "hopinterval", "hop_interval")?.removeSuffix("s")
        tls(query, required = true)?.applyTo(this)
    }

    /** `host:443`, `host:443,5000-6000`, `host:5000-6000` or nothing at all, which means 443. */
    private fun ProxyNode.ports(link: ShareLink, separate: String?) {
        val written = link.portText
        val range = written?.takeIf { ',' in it || '-' in it }
        val hopping = range ?: separate
        val firstHop = hopping?.let {
            firstHoppingPort(it) ?: reject(SkipReason.INCOMPLETE, "$name 缺少端口")
        }
        val port = when {
            written == null -> 443
            range != null -> firstHop
            else -> link.port
        }
        endpoint(link.host, port)
        if (hopping != null) this["ports"] = hopping
    }

    // The core ignores the base port when hopping is configured. An unreadable
    // suffix must not silently turn a hopping node into an ordinary endpoint.
    private fun firstHoppingPort(text: String): Int? {
        var offset = 0
        fun readPort(): Int? {
            val start = offset
            var value = 0
            while (offset < text.length && text[offset] in '0'..'9') {
                if (offset - start == 5) return null
                value = value * 10 + (text[offset++] - '0')
            }
            return value.takeIf { offset > start && it in 1..65535 }
        }
        var first: Int? = null
        while (offset < text.length) {
            val start = readPort() ?: return null
            if (first == null) first = start
            if (offset < text.length && text[offset] == '-') {
                offset++
                val end = readPort() ?: return null
                if (end < start) return null
            }
            if (offset == text.length) return first
            if (text[offset++] != ',' || offset == text.length) return null
        }
        return null
    }

    private fun tuic(link: ShareLink) = node(link, CoreProtocol.TUIC).apply {
        val query = link.query
        val (first, second) = link.login()
        val password = second ?: query.text("password")
        if (password.isNullOrBlank() && query.text("version") == "4" || second == null && query.text("token") != null) {
            require("token", query.text("token") ?: first, "TUIC 节点缺少 UUID 或密码")
        } else {
            require("uuid", first, "TUIC 节点缺少 UUID 或密码")
            require("password", password, "TUIC 节点缺少 UUID 或密码")
        }
        this["congestion-controller"] = query.text("congestion_control", "congestion-controller", "congestion")
        this["udp-relay-mode"] = query.text("udp_relay_mode", "udp-relay-mode")
        if (query.flag("disable_sni")) this["disable-sni"] = true
        if (query.flag("reduce_rtt", "zero_rtt_handshake")) this["reduce-rtt"] = true
        tls(query, required = true)?.applyTo(this)
    }

    private fun wireGuard(link: ShareLink): ProxyNode {
        val query = link.query
        return WireGuard.node(link.name, WireGuard.Settings(
            privateKey = link.user.ifBlank { query.text("privatekey", "private-key", "private_key").orEmpty() },
            addresses = query.strings("address", "ip", "local_address"),
            peers = listOf(WireGuard.Peer(
                server = link.host, port = link.port,
                publicKey = query.text("publickey", "public-key", "public_key", "peer_public_key"),
                presharedKey = query.text("presharedkey", "preshared-key", "pre-shared-key", "pre_shared_key", "psk"),
                reserved = WireGuard.reserved(query["reserved"]),
                keepAlive = query.int("keepalive", "persistentkeepalive"),
            )),
            mtu = query.int("mtu"), dns = query.strings("dns"),
        ))
    }

    private fun socks(link: ShareLink) = node(link, CoreProtocol.SOCKS5).apply { login(link) }

    private fun http(link: ShareLink) = node(link, CoreProtocol.HTTP, defaultPort = if (link.scheme == "https") 443 else null).apply {
        login(link)
        tls(link.query, required = link.scheme == "https" || link.query.flag("tls"))?.applyTo(this)
    }

    private fun ProxyNode.login(link: ShareLink) {
        val (user, password) = link.login()
        this["username"] = user
        this["password"] = password
    }

    private fun snell(link: ShareLink) = node(link, CoreProtocol.SNELL).apply {
        val query = link.query
        require("psk", link.user.ifBlank { query.text("psk").orEmpty() }, "$name 缺少密码")
        val version = query.int("version")
        this["version"] = version
        // Versions 1 and 2 cannot carry UDP and the core refuses the combination.
        if (version != null && version >= 3) this["udp"] = true
        this["obfs-opts"] = query.text("obfs")?.takeUnless(TlsSettings::isOff)?.let {
            mapOf("mode" to it, "host" to query.text("obfs-host", "host"))
        }
    }

    private fun ssh(link: ShareLink) = node(link, CoreProtocol.SSH, defaultPort = 22).apply {
        val (user, password) = link.login()
        require("username", user, "$name 缺少密码")
        this["password"] = password
        this["private-key"] = link.query.text("privatekey", "private-key", "pk")?.let { decodeBase64Text(it)?.takeIf { key -> "PRIVATE KEY" in key } ?: it }
        this["host-key"] = link.query.strings("hostkey", "host-key")
    }

    /** One link lists several port and transport pairs, and each is a node for the core. */
    private fun mieru(link: ShareLink): List<ProxyNode> {
        val pairs = link.rawQuery.split('&').map { percentDecode(it.substringBefore('=')) to percentDecode(it.substringAfter('=', "")) }
        val ports = pairs.filter { it.first == "port" }.map { it.second }
        val transports = pairs.filter { it.first == "protocol" }.map { it.second }
        val base = link.label.ifBlank { link.query.text("profile") ?: "mieru 节点" }
        if (ports.isEmpty() || ports.size != transports.size) throw NodeRejected(SkipReason.INCOMPLETE, "$base 缺少端口")
        val (user, password) = link.login()
        return ports.mapIndexed { index, port ->
            val name = if (ports.size == 1) base else "$base $port/${transports[index]}"
            ProxyNode(name, CoreProtocol.MIERU).apply {
                endpoint(link.host, port.substringBefore('-').toIntOrNull())
                if ('-' in port) { remove("port"); this["port-range"] = port }
                this["transport"] = transports[index].uppercase()
                require("username", user, "$name 缺少密码")
                require("password", password, "$name 缺少密码")
                this["multiplexing"] = link.query.text("multiplexing")
                this["handshake-mode"] = link.query.text("handshake-mode")
                this["traffic-pattern"] = link.query.text("traffic-pattern")
            }
        }
    }

    /** Returns null when the link asks for no TLS and the protocol does not imply it. */
    private fun tls(query: Fields, required: Boolean): TlsSettings? {
        val security = query.text("security")?.lowercase()
        if (!required && security != "reality" && security?.endsWith("tls") != true && !query.flag("tls")) return null
        val key = query.text("pbk", "publickey")
        if (security == "reality" && key == null) throw NodeRejected(SkipReason.INCOMPLETE, UNSUPPORTED_TRANSPORT)
        return TlsSettings(
            serverName = query.text("sni", "peer", "servername"),
            alpn = query.strings("alpn"),
            insecure = query.flag("allowinsecure", "allow_insecure", "insecure", "skip-cert-verify"),
            clientFingerprint = query.text("fp", "fingerprint"),
            certificatePin = query.text("pcs", "pinsha256", "hpkp"),
            reality = key?.let { TlsSettings.Reality(it, query.text("sid", "shortid")) },
            ech = query.text("ech"),
        )
    }

    private fun ProxyNode.transport(
        query: Fields,
        kind: Transport.Kind = Transport.kindOf(query.text("type", "network", "net"), query.text("headertype")),
    ) = Transport(
        kind, path = query.text("path"), hosts = listOfNotNull(query.text("host")),
        serviceName = query.text("servicename", "service-name"), method = query.text("method"),
        earlyData = query.int("ed"), earlyDataHeader = query.text("eh") ?: "Sec-WebSocket-Protocol",
        seed = query.text("seed"), header = query.text("headertype"),
        xhttp = if (kind != Transport.Kind.XHTTP) emptyMap() else {
            val extra = query.text("extra")?.let(::jsonOrNull).orEmpty()
            XhttpOptions.read(extra, this) + ("mode" to (query.text("mode") ?: extra.text("mode")))
        },
    )

    private fun ProxyNode.vmessUser(uuid: String?, alterId: Int?, cipher: String?) {
        require("uuid", uuid, "$name 缺少 UUID")
        // Mihomo requires both fields even when the source format makes them optional.
        this["alterId"] = alterId ?: 0
        this["cipher"] = vmessCipher(cipher)
    }

    private val UUID_AND_ALTER_ID = Regex("([0-9a-fA-F-]{36})-(\\d+)")
}

internal fun jsonOrNull(text: String): Fields? = try {
    BoundedJsonReader.parseObject(text.trim())
} catch (_: SubscriptionImportException) {
    null
}

/** Unknown spellings fall back to automatic selection, which every VMess server accepts. */
internal fun vmessCipher(value: String?): String {
    val name = value?.trim()?.lowercase().orEmpty().replace("-ietf-", "-")
    return if (name in setOf("none", "zero", "aes-128-cfb", "aes-128-gcm", "chacha20-poly1305")) name else "auto"
}

internal fun flow(value: String?): String? = value?.trim()?.lowercase()?.takeUnless(TlsSettings::isOff)

internal fun ProxyNode.packetEncoding(value: String?) {
    this["packet-encoding"] = when (value?.lowercase()) {
        "xudp" -> "xudp"
        "packet", "packetaddr" -> "packetaddr"
        else -> null
    }
}
