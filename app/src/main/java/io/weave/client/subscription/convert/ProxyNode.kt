package io.weave.client.subscription.convert

import java.net.IDN

/** One core outbound being built. Blank settings are left out, so the core applies its default. */
internal class ProxyNode(name: String, val protocol: CoreProtocol) {
    val name = readableText(name)
    private val fields = linkedMapOf<String, Any?>("name" to this.name, "type" to protocol.type)

    operator fun set(key: String, value: Any?) {
        clean(value)?.let { fields[key] = it }
    }

    operator fun get(key: String): Any? = fields[key]

    fun remove(key: String) { fields.remove(key) }

    fun reject(reason: SkipReason, message: String): Nothing = throw NodeRejected(reason, message)

    fun endpoint(server: String?, port: Int?) {
        val host = server?.trim()?.removeSurrounding("[", "]")
        if (host.isNullOrEmpty()) reject(SkipReason.INCOMPLETE, "$name 缺少服务器地址")
        if (port == null || port !in 1..65535) reject(SkipReason.INCOMPLETE, "$name 缺少端口")
        this["server"] = asciiHost(host)
        this["port"] = port
    }

    /** Adds a setting without which the protocol cannot authenticate. */
    fun require(key: String, value: String?, message: String) {
        if (value.isNullOrBlank()) reject(SkipReason.INCOMPLETE, message)
        this[key] = value
    }

    fun toMap(): Map<String, Any?> {
        if (protocol.udpSwitch && "udp" !in fields) fields["udp"] = true
        return fields
    }

    private fun clean(value: Any?): Any? = when (value) {
        null -> null
        is String -> (if (PEM in value) value.lines().joinToString("\n", transform = ::readableText) else readableText(value))
            .takeIf(String::isNotBlank)
        is Map<*, *> -> buildMap { for ((key, child) in value) clean(child)?.let { put(key as String, it) } }.takeIf { it.isNotEmpty() }
        is List<*> -> value.mapNotNull(::clean).takeIf { it.isNotEmpty() }
        else -> value
    }

    private companion object {
        /** Certificates and keys are the only values whose line breaks carry meaning. */
        const val PEM = "-----BEGIN "
    }

    private fun asciiHost(host: String): String =
        if (host.all { it.code < 0x80 }) host else runCatching { IDN.toASCII(host) }.getOrDefault(host)
}
