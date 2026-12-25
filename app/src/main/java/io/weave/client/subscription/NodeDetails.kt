package io.weave.client.subscription

import io.weave.client.subscription.convert.CoreProtocol
import java.net.URLEncoder
import java.util.Base64

/** Only display known protocol values. Even a provider's cipher/network fields are untrusted. */
internal data class NodeDetails(val transport: String?, val encryption: String?, val udp: Boolean?) {
    companion object {
        private val transports = setOf("tcp", "ws", "grpc", "http", "h2", "xhttp", "httpupgrade", "kcp", "quic", "udp")
        private val ciphers = ManualNodeDraft.ciphers + listOf("auto", "none", "zero", "aes-192-gcm",
            "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm", "2022-blake3-chacha20-poly1305",
            "aes-128-cfb", "aes-256-cfb", "chacha20", "xchacha20-ietf-poly1305")

        fun read(raw: Map<String, Any?>): NodeDetails {
            val protocol = CoreProtocol.entries.find { it.type == raw["type"] }
            val quic = raw["type"] in listOf("tuic", "hysteria", "hysteria2")
            val transport = when {
                "network" in raw -> (raw["network"] as? String)?.takeIf { it in transports }
                quic -> "QUIC"
                protocol == CoreProtocol.WIREGUARD -> "UDP"
                protocol != null && protocol.type !in setOf("openvpn", "mieru", "tailscale") -> "TCP"
                else -> null
            }
            val tls = when {
                "reality-opts" in raw -> "REALITY"
                raw["tls"] == true || quic || raw["type"] in listOf("trojan", "anytls") -> "TLS"
                else -> null
            }
            val cipher = (raw["cipher"] as? String)?.takeIf { it in ciphers }
            val udp = when {
                protocol == CoreProtocol.HTTP -> false
                quic -> true
                protocol?.udpSwitch == true || protocol == CoreProtocol.SOCKS5 -> raw["udp"] == true
                else -> raw["udp"] as? Boolean
            }
            return NodeDetails(transport, listOfNotNull(cipher, tls).joinToString(" · ").ifEmpty { null }, udp)
        }
    }
}

/** Reject the whole export if even one option would be lost or added by the real importer. */
internal object NodeShareLink {
    fun export(raw: Map<String, Any?>): String? {
        val candidate = candidate(raw) ?: return null
        if (candidate.length > 32 * 1024) return null
        return try {
            val inline = QrSubscriptionDecoder().decode(candidate) as? QrSubscriptionInput.InlinePayload ?: return null
            val parser = SubscriptionPayloadParser()
            val back = parser.runtimeNodes(parser.normalizeForMihomo(inline.payload)).singleOrNull() ?: return null
            candidate.takeIf { normalized(back) == normalized(raw) }
        } catch (_: Exception) {
            null
        }
    }

    private fun normalized(raw: Map<String, Any?>) = raw.toMutableMap().apply {
        if (get("network") == "tcp") remove("network")
        if (get("tls") == false) remove("tls")
        if (get("udp") == false) remove("udp")
        if (get("type") == "vmess") {
            putIfAbsent("alterId", 0)
            putIfAbsent("cipher", "auto")
        }
    }

    private fun escape(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun candidate(raw: Map<String, Any?>): String? {
        val protocol = CoreProtocol.entries.singleOrNull { it.type == raw["type"] } ?: return null
        val name = raw["name"] as? String ?: return null
        val server = raw["server"] as? String ?: return null
        if (server.isBlank() || server.any { it.isWhitespace() || it.isISOControl() || it in "/?#@[]%" }) return null
        val host = if (':' in server) "[$server]" else server
        val port = raw["port"] as? Int ?: return null
        val password = raw["password"] as? String
        val login = when (protocol) {
            CoreProtocol.SHADOWSOCKS -> Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("${raw["cipher"]}:" + (password ?: return null)).encodeToByteArray())
            CoreProtocol.VLESS, CoreProtocol.VMESS -> escape(raw["uuid"] as? String ?: return null)
            CoreProtocol.TROJAN, CoreProtocol.HYSTERIA2, CoreProtocol.ANYTLS -> escape(password ?: return null)
            CoreProtocol.SOCKS5 -> if (password == null) "" else
                escape(raw["username"] as? String ?: return null) + ":" + escape(password)
            else -> return null
        }
        val ws = raw["ws-opts"] as? Map<*, *>
        val reality = raw["reality-opts"] as? Map<*, *>
        val params = linkedMapOf(
            "type" to raw["network"], "path" to ws?.get("path"),
            "host" to (ws?.get("headers") as? Map<*, *>)?.get("Host"),
            "serviceName" to (raw["grpc-opts"] as? Map<*, *>)?.get("grpc-service-name"),
            "sni" to (raw["sni"] ?: raw["servername"]), "fp" to raw["client-fingerprint"],
            "pbk" to reality?.get("public-key"), "sid" to reality?.get("short-id"),
            "alpn" to (raw["alpn"] as? List<*>)?.joinToString(","), "flow" to raw["flow"],
            "packetEncoding" to raw["packet-encoding"], "pcs" to raw["fingerprint"],
            "encryption" to if (protocol == CoreProtocol.VMESS) raw["cipher"] else raw["encryption"],
            "obfs" to raw["obfs"], "obfs-password" to raw["obfs-password"], "mport" to raw["ports"],
        )
        if (raw["tls"] == true) params["security"] = if (reality != null) "reality" else "tls"
        if (raw["skip-cert-verify"] == true) params["insecure"] = "1"
        if (protocol.udpSwitch && raw["udp"] != true) params["udp"] = "0"
        val query = params.filterValues { it != null }.entries.joinToString("&") { (key, value) ->
            "$key=${escape(value.toString())}"
        }
        val authority = if (login.isEmpty()) host else "$login@$host"
        val suffix = if (query.isEmpty()) "" else "?$query"
        return "${protocol.type}://$authority:$port$suffix#${escape(name)}"
    }
}
