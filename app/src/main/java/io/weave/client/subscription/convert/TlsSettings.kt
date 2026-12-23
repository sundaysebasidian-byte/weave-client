package io.weave.client.subscription.convert

import io.weave.client.subscription.decodeSubscriptionEnvelope
import java.util.Base64

/** TLS of one node, independent of the format it came from. The only code that writes core TLS keys. */
internal class TlsSettings(
    val serverName: String? = null,
    val alpn: List<String> = emptyList(),
    val insecure: Boolean = false,
    /** Browser imitated by the handshake. */
    val clientFingerprint: String? = null,
    /** SHA-256 of the server certificate, as hex or Base64. */
    val certificatePin: String? = null,
    val reality: Reality? = null,
    val ech: String? = null,
    val clientCertificate: String? = null,
    val clientKey: String? = null,
) {
    class Reality(val publicKey: String, val shortId: String?)

    fun applyTo(node: ProxyNode) {
        val protocol = node.protocol
        if (reality != null && !protocol.reality) node.reject(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
        if (protocol.optionalTls) node["tls"] = true
        protocol.serverNameKey?.let { node[it] = serverName }
        for ((key, value) in fields(node)) {
            if (key != "client-fingerprint" || protocol.clientFingerprint) node[key] = value
        }
    }

    /** Everything except the switch and the server name, whose spelling depends on the protocol. */
    fun fields(node: ProxyNode): Map<String, Any?> = buildMap {
        put("alpn", alpn)
        if (insecure) put("skip-cert-verify", true)
        put("fingerprint", certificatePin?.let { pinnedSha256(it, node) })
        put("client-fingerprint", browser())
        put("certificate", clientCertificate)
        put("private-key", clientKey)
        reality?.let {
            put("reality-opts", mapOf("public-key" to urlSafeKey(it.publicKey), "short-id" to it.shortId))
        }
        echOptions()?.let { put("ech-opts", it) }
    }

    private fun browser(): String? {
        val asked = clientFingerprint?.trim()?.lowercase().orEmpty()
        return when {
            // REALITY handshakes are impossible without a uTLS fingerprint.
            asked.isEmpty() || asked == "none" -> DEFAULT_BROWSER.takeIf { reality != null }
            asked in BROWSERS -> asked
            // Names such as hellochrome_120 exist only in other cores.
            else -> BROWSERS.firstOrNull { it in asked } ?: DEFAULT_BROWSER
        }
    }

    private fun pinnedSha256(value: String, node: ProxyNode): String? {
        val pin = value.substringBefore(',').trim()
        val hex = pin.replace(":", "")
        if (HEX_SHA256.matches(hex)) return hex.lowercase()
        val bytes = runCatching { Base64.getDecoder().decode(pin) }.getOrNull()
        if (bytes?.size == 32) return bytes.joinToString("") { "%02x".format(it) }
        // Without the pin the normal certificate check still applies, unless that is off as well.
        if (insecure) node.reject(SkipReason.OPTION, UNSUPPORTED_TRANSPORT)
        return null
    }

    private fun echOptions(): Map<String, Any?>? {
        val value = ech?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (runCatching { Base64.getDecoder().decode(value) }.isSuccess) return mapOf("enable" to true, "config" to value)
        // Xray also accepts "name+https://resolver"; the core asks its own resolver for that name.
        val name = value.substringBefore('+').takeIf { '+' in value && "://" !in it }
        return mapOf("enable" to true, "query-server-name" to name)
    }

    private fun urlSafeKey(value: String) = value.trim().trimEnd('=').replace('+', '-').replace('/', '_')

    companion object {
        const val DEFAULT_BROWSER = "chrome"
        private val BROWSERS = listOf(
            "chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "randomized", "random",
        )
        private val HEX_SHA256 = Regex("[0-9a-fA-F]{64}")

        /** `security`, `encryption` and similar fields all use the same words for "no". */
        fun isOff(value: String?): Boolean = value.isNullOrBlank() || value.equals("none", true) || value == "0" || value.equals("false", true)
    }
}

internal const val UNSUPPORTED_TRANSPORT = "该 V2Ray 传输方式暂不支持，请导出 Clash YAML 或节点链接"
