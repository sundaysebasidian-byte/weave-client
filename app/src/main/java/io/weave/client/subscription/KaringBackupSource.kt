package io.weave.client.subscription

import java.nio.charset.CharacterCodingException
import java.io.FilterInputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/** Reads only the owner's official backup. No archive extraction or source-app private paths. */
internal class KaringBackupSource {
    fun catalogue(input: InputStream, checkActive: () -> Unit = {}): List<ClientSourceRecord> {
        var compressed = 0L
        val bounded = object : FilterInputStream(input) {
            override fun read(): Int {
                checkActive()
                return `in`.read().also { if (it >= 0) checkSize(1) }
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                checkActive()
                val count = `in`.read(b, off, len)
                if (count == 0) {
                    // Some document providers return zero from a positive-length read.
                    // Recover before ZipInputStream's internal fill loop can spin, and
                    // respect cancellation before starting the fallback provider read.
                    val single = read()
                    if (single < 0) return -1
                    b[off] = single.toByte()
                    return 1
                }
                if (count > 0) checkSize(count)
                return count
            }
            fun checkSize(count: Int) { compressed += count; require(compressed <= MAX_BYTES) { "订阅内容超过大小限制" } }
        }
        var index: String? = null
        var total = 0L
        val names = mutableSetOf<String>()
        val buffer = ByteArray(8192)
        ZipInputStream(bounded).use { zip ->
            while (true) {
                checkActive()
                val entry = zip.nextEntry ?: break
                val name = entry.name
                require(names.size < 128 && names.add(name) && safeEntryName(name)) { "订阅文件格式无效" }
                val output = if (name == INDEX && !entry.isDirectory) LocalSubscriptionBuffer(8192) else null
                var size = 0L
                while (true) {
                    checkActive()
                    val count = zip.read(buffer); if (count < 0) break
                    total += count; size += count
                    require(total <= MAX_BYTES && (name != INDEX || size <= 5L * 1024 * 1024)) { "订阅内容超过大小限制" }
                    output?.write(buffer, 0, count)
                }
                if (output != null) {
                    index = try { output.decodeLocalUtf8() }
                    catch (_: CharacterCodingException) { throw SubscriptionImportException("订阅内容不是有效 UTF-8") }
                }
                zip.closeEntry()
            }
        }
        checkActive()
        // The export index is JSON. Avoid a second YAML object tree and YAML-only coercions.
        val root = BoundedJsonReader.parseObject(requireNotNull(index) { "请选择 Karing 官方备份文件" })
        val items = root["items"] as? List<*> ?: throw SubscriptionImportException("订阅文件格式无效")
        require(items.size <= 256) { "订阅文件格式无效" }
        val groupIds = mutableSetOf<String>()
        return items.map { value ->
            checkActive()
            val group = value as? Map<*, *> ?: throw SubscriptionImportException("订阅文件格式无效")
            val groupId = group["groupid"] as? String ?: throw SubscriptionImportException("订阅文件格式无效")
            require(groupId.isNotBlank() && groupIds.add(groupId)) { "订阅文件格式无效" }
            val name = (group["remark"] as? String)?.trim()?.let(LocalSubscriptionNameLimit::truncate)?.takeIf { it.isNotEmpty() } ?: "Imported subscription"
            val servers = group["servers"] as? List<*> ?: throw SubscriptionImportException("订阅文件格式无效")
            require(servers.size <= 5000 && servers.all { it is Map<*, *> }) { "订阅文件格式无效" }
            val supported = servers.isNotEmpty() && servers.all { safeNode(it as Map<*, *>) }
            val reason = if (servers.isEmpty()) "订阅中没有可用节点" else if (!supported) "Karing 节点含未支持选项，请导出兼容配置" else null
            ClientSourceRecord(ClientSourceEntry(UUID.randomUUID().toString(), name, supported, reason), "local://user-selected-file", expectedNodes = servers.size, read = {
                require(supported) { reason ?: "订阅文件格式无效" }
                KaringDataJson.encode(mapOf("outbounds" to servers.map { raw ->
                    (raw as Map<*, *>).filterKeys { it !in METADATA }
                }))
            })
        }
    }
    private fun safeNode(node: Map<*, *>): Boolean {
        if (node.keys.any { it !in NODE_FIELDS && it !in METADATA }) return false
        if (TEXT_FIELDS.any { node[it] != null && node[it] !is String }) return false
        val port = node["server_port"]
        if (port !is Int && port !is Long || (port as Number).toLong() !in 1..65535) return false
        fun present(key: String) = !(node[key] as? String).isNullOrBlank()
        if (!present("server")) return false
        val complete = when (node["type"]) {
            "http", "socks" -> true
            "vmess", "vless" -> present("uuid")
            "trojan", "hysteria2" -> present("password")
            "shadowsocks" -> present("method") && present("password")
            "tuic" -> present("uuid") && present("password")
            else -> false
        }
        if (!complete) return false
        val tls = node["tls"] as? Map<*, *>
        if (node["tls"] != null && tls == null) return false
        if (tls != null && tls.keys.any { it !in TLS_FIELDS }) return false
        if (tls != null && (TLS_FLAGS.any { tls[it] != null && tls[it] !is Boolean } ||
            tls["server_name"] != null && tls["server_name"] !is String)) return false
        val reality = tls?.get("reality") as? Map<*, *>
        if (tls?.get("reality") != null && reality == null) return false
        if (reality != null && (reality["enabled"] != true || tls["enabled"] != true)) return false
        if (reality != null && reality.keys.any { it !in REALITY_FIELDS }) return false
        if (reality != null && REALITY_TEXT.any { reality[it] != null && reality[it] !is String }) return false
        val transport = node["transport"] as? Map<*, *>
        if (node["transport"] != null && transport == null) return false
        if (transport != null && (transport["type"] !in TRANSPORT_TYPES || transport.keys.any {
            it !in TRANSPORT_FIELDS })) return false
        if (transport != null && TRANSPORT_TEXT.any { transport[it] != null && transport[it] !is String }) return false
        val headers = transport?.get("headers") as? Map<*, *>
        if (transport?.get("headers") != null && headers == null) return false
        // Only offer a group when the converter can carry all of its supplied options.
        if (transport?.get("type") == "ws" && !(transport["service_name"] as? String).isNullOrBlank()) return false
        if (transport?.get("type") == "grpc" &&
            (!headers.isNullOrEmpty() || !(transport["path"] as? String).isNullOrBlank())) return false
        if (!headers.isNullOrEmpty()) {
            val host = headers.entries.singleOrNull() ?: return false
            if (!(host.key as? String).equals("Host", ignoreCase = true)) return false
            if (!canWriteYamlHost(host.value as? String ?: return false)) return false
        }
        return true
    }
    private fun safeEntryName(name: String): Boolean = name.isNotBlank() && name.length <= 512 &&
        !name.startsWith('/') && '\\' !in name && ':' !in name && '\u0000' !in name &&
        name.removeSuffix("/").split('/').none { it.isBlank() || it == "." || it == ".." }
    private companion object {
        const val INDEX = "karing_subscribe.json"
        const val MAX_BYTES = 20L * 1024 * 1024
        val METADATA = setOf("groupid", "attach", "latency", "outlet_ip", "outlet_region")
        val TLS_FIELDS = setOf("enabled", "server_name", "insecure", "reality")
        val REALITY_FIELDS = setOf("enabled", "public_key", "short_id")
        val TRANSPORT_TYPES = setOf("ws", "grpc")
        val TRANSPORT_FIELDS = setOf("type", "path", "headers", "service_name")
        val TLS_FLAGS = arrayOf("enabled", "insecure")
        val REALITY_TEXT = arrayOf("public_key", "short_id")
        val TRANSPORT_TEXT = arrayOf("path", "service_name")
        val TEXT_FIELDS = setOf("type", "tag", "server", "uuid", "password", "username", "method")
        val NODE_FIELDS = TEXT_FIELDS + setOf("server_port", "tls", "transport")
    }
}

/** The bounded reader's maps/lists/scalars are emitted as data-only JSON for the existing parser. */
internal object KaringDataJson {
    fun encode(value: Any?): String = buildString { write(value) }

    private fun StringBuilder.write(value: Any?) {
        when (value) {
            null -> append("null")
            is String -> {
                append('"')
                for (c in value) when (c) {
                    '"' -> append("\\\""); '\\' -> append("\\\\")
                    '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
                    else -> if (c.code < 32) append("\\u00").append(HEX[c.code / 16]).append(HEX[c.code % 16]) else append(c)
                }
                append('"')
            }
            is Boolean -> append(value)
            is Number -> {
                val text = value.toString()
                require(text.toDoubleOrNull()?.isFinite() == true) { "订阅文件格式无效" }
                append(text)
            }
            is Map<*, *> -> {
                append('{')
                var first = true
                for ((key, element) in value) {
                    require(key is String)
                    if (!first) append(',')
                    first = false
                    write(key); append(':'); write(element)
                }
                append('}')
            }
            is List<*> -> {
                append('[')
                var first = true
                for (element in value) {
                    if (!first) append(',')
                    first = false
                    write(element)
                }
                append(']')
            }
            else -> throw SubscriptionImportException("订阅文件格式无效")
        }
    }

    private const val HEX = "0123456789abcdef"
}
