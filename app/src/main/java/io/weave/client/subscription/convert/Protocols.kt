package io.weave.client.subscription.convert

import java.util.Base64

// Protocol details that several source formats have in common.

internal const val UNSUPPORTED_SS_PLUGIN = "暂不支持带 plugin 参数的 Shadowsocks URI，请导入 Clash YAML"

internal object Shadowsocks {
    fun credentials(node: ProxyNode, cipher: String?, password: String?) {
        if (cipher.isNullOrBlank()) node.reject(SkipReason.INCOMPLETE, "${node.name} 缺少加密方式或密码")
        val method = cipher(cipher)
        node["cipher"] = method
        if (method == "none") node["password"] = password.orEmpty().ifBlank { "none" }
        else node.require("password", password, "${node.name} 缺少密码")
    }

    fun cipher(value: String): String = when (val name = value.trim().lowercase()) {
        "chacha20-poly1305" -> "chacha20-ietf-poly1305"
        "xchacha20-poly1305" -> "xchacha20-ietf-poly1305"
        "aead_aes_128_gcm" -> "aes-128-gcm"
        "aead_aes_256_gcm" -> "aes-256-gcm"
        "aead_chacha20_poly1305" -> "chacha20-ietf-poly1305"
        "plain", "dummy" -> "none"
        else -> name
    }

    /** SIP003 `name;key=value;flag`. A backslash escapes the next character. */
    fun plugin(node: ProxyNode, specification: String) = plugin(node, specification.substringBefore(';'), specification.substringAfter(';', ""))

    fun plugin(node: ProxyNode, plugin: String, options: String) {
        val name = plugin.trim().lowercase()
        if (TlsSettings.isOff(name)) return
        val values = pluginOptions(options)
        when (name) {
            "obfs-local", "simple-obfs", "obfs" -> {
                node["plugin"] = "obfs"
                node["plugin-opts"] = mapOf("mode" to (values["obfs"] ?: values["mode"] ?: "http"), "host" to (values["obfs-host"] ?: values["host"]))
            }
            "v2ray-plugin", "xray-plugin", "gost-plugin" -> {
                // Without a mode the plugin uses WebSocket; QUIC and gRPC have no counterpart in the core.
                val mode = values["mode"] ?: values["obfs"]
                if (mode != null && mode !in setOf("websocket", "ws")) node.reject(SkipReason.OPTION, UNSUPPORTED_SS_PLUGIN)
                node["plugin"] = if (name == "gost-plugin") name else "v2ray-plugin"
                node["plugin-opts"] = buildMap {
                    put("mode", "websocket")
                    put("host", values["host"] ?: values["obfs-host"])
                    put("path", values["path"])
                    if (values.flag("tls")) put("tls", true)
                    // Multiplexing is on unless the provider turned it off.
                    put("mux", values["mux"]?.let { it != "0" && it != "false" })
                }
            }
            "shadow-tls", "shadowtls" -> shadowTls(node, values["host"] ?: values["sni"], values["password"] ?: values["passwd"],
                values["version"]?.toIntOrNull() ?: listOf(3, 2, 1).firstOrNull { "v$it" in values })
            "kcptun" -> {
                node["plugin"] = "kcptun"
                node["plugin-opts"] = values.mapValues { (_, value) -> value.toIntOrNull() ?: value }
            }
            else -> node.reject(SkipReason.OPTION, UNSUPPORTED_SS_PLUGIN)
        }
    }

    fun shadowTls(node: ProxyNode, host: String?, password: String?, version: Int?, tls: TlsSettings? = null) {
        if (host.isNullOrBlank()) node.reject(SkipReason.INCOMPLETE, UNSUPPORTED_SS_PLUGIN)
        node["plugin"] = "shadow-tls"
        node["client-fingerprint"] = tls?.fields(node)?.get("client-fingerprint") ?: TlsSettings.DEFAULT_BROWSER
        node["plugin-opts"] = buildMap {
            put("host", host)
            put("password", password)
            put("version", version ?: 2)
            put("alpn", tls?.alpn)
            if (tls?.insecure == true) put("skip-cert-verify", true)
        }
    }

    private fun pluginOptions(text: String): Map<String, String> = buildMap {
        val part = StringBuilder()
        var key: String? = null
        fun finish() {
            val name = key ?: part.toString()
            if (name.isNotBlank()) put(name.trim(), if (key == null) "true" else part.toString())
            part.setLength(0)
            key = null
        }
        var index = 0
        while (index < text.length) {
            when (val char = text[index++]) {
                '\\' -> if (index < text.length) part.append(text[index++])
                ';' -> finish()
                '=' -> if (key == null) { key = part.toString(); part.setLength(0) } else part.append(char)
                else -> part.append(char)
            }
        }
        finish()
    }
}

internal object Hysteria {
    // Hysteria 1 needs both sides' bandwidth. These are the values of its own client template.
    const val DEFAULT_UP = "10"
    const val DEFAULT_DOWN = "50"

    fun obfs(node: ProxyNode, type: String?, password: String?) {
        // Some panels only send the password; there was a single disguise for years.
        val name = type?.takeUnless(TlsSettings::isOff)?.lowercase() ?: "salamander".takeIf { type == null && password != null } ?: return
        node["obfs"] = name
        node.require("obfs-password", password, "${node.name} 缺少密码")
    }
}

internal object WireGuard {
    class Peer(
        val server: String?, val port: Int?, val publicKey: String?, val presharedKey: String? = null,
        val reserved: List<Int> = emptyList(), val allowed: List<String> = emptyList(), val keepAlive: Int? = null,
    )

    class Settings(
        val privateKey: String, val addresses: List<String>, val peers: List<Peer>,
        val mtu: Int? = null, val dns: List<String> = emptyList(),
        /** AmneziaWG's disguise, already in the core's spelling. */
        val amnezia: Map<String, Any?> = emptyMap(),
    )

    fun node(name: String, settings: Settings) = ProxyNode(name, CoreProtocol.WIREGUARD).apply {
        val peers = settings.peers
        val first = peers.firstOrNull()
        endpoint(first?.server, first?.port)
        require("private-key", settings.privateKey, "WireGuard URI 需要私钥与地址字段，当前请导入 Clash YAML")
        val address = settings.addresses.map { it.trim().removeSurrounding("[", "]") }
        val ipv4 = address.firstOrNull { ':' !in it }
        val ipv6 = address.firstOrNull { ':' in it }
        if (ipv4 == null && ipv6 == null) reject(SkipReason.INCOMPLETE, "WireGuard URI 需要私钥与地址字段，当前请导入 Clash YAML")
        this["ip"] = ipv4
        this["ipv6"] = ipv6
        this["mtu"] = settings.mtu
        this["persistent-keepalive"] = peers.firstNotNullOfOrNull(Peer::keepAlive)
        if (peers.size == 1) for ((key, value) in peer(first!!) - setOf("server", "port")) this[key] = value
        else {
            remove("server")
            remove("port")
            this["peers"] = peers.map { peer(it).toMutableMap().also { row -> if (it.allowed.isEmpty()) row["allowed-ips"] = listOf("0.0.0.0/0", "::/0") } }
        }
        // Resolvers inside the tunnel only matter when names are resolved there.
        val resolvers = settings.dns.filter { it.all { char -> char.isLetterOrDigit() || char in ".:" } && it.any { char -> char == '.' || char == ':' } }
        if (resolvers.isNotEmpty()) {
            this["remote-dns-resolve"] = true
            this["dns"] = resolvers
        }
        this["amnezia-wg-option"] = settings.amnezia
    }

    private fun ProxyNode.peer(peer: Peer): Map<String, Any?> {
        val host = peer.server?.trim()?.removeSurrounding("[", "]")?.trim()
        if (host.isNullOrBlank() || peer.port == null || peer.port !in 1..65535 || peer.publicKey.isNullOrBlank()) {
            reject(SkipReason.INCOMPLETE, "WireGuard URI 需要私钥与地址字段，当前请导入 Clash YAML")
        }
        return mapOf(
            "server" to host, "port" to peer.port,
            "public-key" to peer.publicKey, "pre-shared-key" to peer.presharedKey,
            "reserved" to peer.reserved, "allowed-ips" to peer.allowed,
        )
    }

    /** Cloudflare WARP's client id: `1,2,3`, `[1,2,3]` or Base64 of the three bytes. */
    fun reserved(value: Any?): List<Int> {
        val numbers = when (value) {
            is List<*> -> value.map { item ->
                // Reject fractional, nonfinite and overflowing values before byte validation.
                // Numeric YAML/JSON scalars such as 1.0 still denote the exact integer 1.
                when (item) {
                    is Number -> runCatching { item.toString().toBigDecimal().intValueExact() }.getOrNull()
                    else -> item?.toString()?.trim()?.toIntOrNull()
                }
            }
            is String -> value.trim().removeSurrounding("[", "]").let { text ->
                if (',' in text) text.split(',').map { it.trim().toIntOrNull() }
                else runCatching { Base64.getDecoder().decode(text).map { it.toInt() and 0xff } }.getOrDefault(emptyList())
            }
            else -> emptyList()
        }
        return if (numbers.size == 3 && numbers.all { it != null && it in 0..255 }) numbers.filterNotNull() else emptyList()
    }

    private val AMNEZIA_NUMBERS = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "itime")
    private val AMNEZIA_TEXTS = setOf("h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5", "j1", "j2", "j3")

    /** [values] has lower-case keys. */
    fun amnezia(values: Fields): Map<String, Any?> = buildMap {
        for (key in AMNEZIA_NUMBERS) values.int(key)?.let { put(key, it) }
        for (key in AMNEZIA_TEXTS) values.text(key)?.let { put(key, it) }
    }
}
