package io.weave.client.subscription

import java.util.UUID

internal const val MANUAL_PROXY_SOURCE = "local://weave-manual-proxy-v1"
internal fun String.isManualSource() = this == MANUAL_SOCKS_SOURCE || this == MANUAL_PROXY_SOURCE

internal enum class ManualProtocol(val type: String, val label: String) {
    SOCKS("socks5", "SOCKS5"), HTTP("http", "HTTP"), SHADOWSOCKS("ss", "Shadowsocks"),
    TROJAN("trojan", "Trojan"), VLESS("vless", "VLESS"), VMESS("vmess", "VMess"), HY2("hysteria2", "Hysteria 2");

    val usesId get() = this == VMESS || this == VLESS
    val usesUser get() = this == SOCKS || this == HTTP
    val supportsTls get() = this == HTTP || usesId
    val requiresTls get() = this == TROJAN || this == HY2
    val source get() = if (this == SOCKS) MANUAL_SOCKS_SOURCE else MANUAL_PROXY_SOURCE
}

internal sealed interface ManualNodeDraft {
    val name: String
    val host: String
    val port: String
    val user: String
    val password: String
    val protocol: ManualProtocol
    val tls: Boolean get() = false
    val sni: String get() = ""
    val cipher: String get() = ciphers.first()
    fun materialize(previous: Map<String, Any?> = emptyMap()): Map<String, Any?>

    companion object {
        val ciphers = listOf("aes-256-gcm", "aes-128-gcm", "chacha20-ietf-poly1305")
        fun read(raw: Map<String, Any?>): ManualNodeDraft? {
            val protocol = ManualProtocol.entries.singleOrNull { it.type == raw["type"] } ?: return null
            if (protocol == ManualProtocol.SOCKS) return ManualSocksNode.read(raw)
            val draft = ManualProxyDraft(
                protocol, raw["name"] as? String ?: return null, raw["server"] as? String ?: return null,
                (raw["port"] as? Int)?.toString() ?: return null, raw["username"] as? String ?: "",
                raw[if (protocol.usesId) "uuid" else "password"] as? String ?: "",
                raw["tls"] == true || protocol.requiresTls, raw[if (protocol.usesId) "servername" else "sni"] as? String ?: "",
                if (protocol == ManualProtocol.SHADOWSOCKS) raw["cipher"] as? String ?: return null else ciphers.first()
            )
            // Reject unrepresented transports, plugins and TLS options instead of silently downgrading.
            val normalized = raw.toMutableMap()
            if (normalized["network"] == "tcp" && protocol.usesId) normalized.remove("network")
            if (protocol.supportsTls) normalized.putIfAbsent("tls", false)
            if (protocol == ManualProtocol.VMESS) {
                normalized.putIfAbsent("cipher", "auto")
                normalized.putIfAbsent("alterId", 0)
            }
            return try { draft.takeIf { it.materialize() == normalized } } catch (_: IllegalArgumentException) { null }
        }
    }
}

internal class ManualProxyDraft(
    override val protocol: ManualProtocol,
    override val name: String,
    override val host: String,
    override val port: String,
    override val user: String,
    override val password: String,
    override val tls: Boolean,
    override val sni: String,
    override val cipher: String,
) : ManualNodeDraft {
    override fun materialize(previous: Map<String, Any?>): Map<String, Any?> {
        require(protocol != ManualProtocol.SOCKS)
        require(previous.isEmpty() || previous["type"] == protocol.type && previous["name"] == name &&
            ManualNodeDraft.read(previous) != null)
        require(if (protocol.requiresTls) tls else protocol.supportsTls || !tls)
        require(user.isEmpty() || protocol.usesUser)
        require(protocol.usesUser || password.isNotBlank())
        val checks = ManualSocksNode(name, host, port, if (protocol.usesUser) user else "required", password)
        val node = checks.materialize().toMutableMap()
        node["type"] = protocol.type
        node.remove("udp")
        if (!protocol.usesUser) node.remove("username")
        if (protocol.usesId) {
            require(UUID.fromString(password).toString().equals(password, ignoreCase = true))
            node["uuid"] = password
            node.remove("password")
        }
        if (protocol.supportsTls) node["tls"] = tls
        if (sni.isNotEmpty()) {
            require(tls)
            ManualSocksNode(name, sni, port, "", "").materialize()
            node[if (protocol.usesId) "servername" else "sni"] = sni
        }
        if (protocol == ManualProtocol.VMESS) {
            node["alterId"] = 0
            node["cipher"] = "auto"
        } else if (protocol == ManualProtocol.SHADOWSOCKS) {
            require(cipher in ManualNodeDraft.ciphers)
            node["cipher"] = cipher
        }
        return node
    }
}
