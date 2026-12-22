package io.weave.client.subscription

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

enum class SubscriptionFormat {
    URI_LIST,
    CLASH_YAML,
    SING_BOX_JSON,
    V2RAY_JSON,
}

data class ParsedSubscription(
    val format: SubscriptionFormat,
    val nodeCount: Int,
    val protocols: Set<String>,
    val nodes: List<ParsedNode>,
)

data class ParsedNode(
    val name: String,
    val protocol: String,
)

class SubscriptionImportException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * Parses only enough untrusted input to classify it and build safe metadata.
 *
 * The parser returns only safe metadata. Runtime conversion is kept in this class and emits a
 * temporary Clash provider without copying credentials into UI state or diagnostic messages.
 */
class SubscriptionPayloadParser {
    fun parse(input: String): ParsedSubscription {
        val payload = documentText(input)
        if (payload.isEmpty()) {
            throw SubscriptionImportException("订阅内容为空")
        }
        rejectHtml(payload)

        detectStructured(payload)?.let { return it }

        // A number of Clash panels (including older Walless endpoints) wrap the complete YAML or
        // JSON document in Base64 even when the selected target is Clash.  Decode once, then run
        // the same structured detectors again; treating the decoded document as a URI list would
        // otherwise report "no usable nodes" despite a valid `proxies:` section.
        val uriPayload = if (':' in payload && payload.lineSequence().any(::looksLikeProxyUri)) {
            payload
        } else {
            decodeBase64(payload).also { decoded ->
                rejectHtml(decoded)
                detectStructured(decoded)?.let { return it }
            }
        }

        val protocols = sortedSetOf<String>()
        val nodes = uriPayload.lineSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { value ->
                val (base, rawFragment) = splitUriAndFragment(value)
                val uri = runCatching { URI(base) }.getOrNull()
                val scheme = uri?.scheme?.lowercase() ?: throw SubscriptionImportException("节点地址格式无效，未导入任何节点")
                if (scheme !in SUPPORTED_URI_SCHEMES) {
                    throw SubscriptionImportException("订阅包含暂不支持的节点协议，未导入任何节点")
                }
                protocols.add(scheme)
                ParsedNode(
                    name = decodePart(rawFragment).ifBlank { "$scheme 节点" },
                    protocol = scheme,
                )
            }
            .toList()

        if (nodes.isEmpty()) {
            throw SubscriptionImportException("未识别到受支持的节点或配置")
        }

        return ParsedSubscription(
            format = SubscriptionFormat.URI_LIST,
            nodeCount = nodes.size,
            protocols = protocols,
            nodes = nodes,
        )
    }

    /**
     * Converts URI lists, sing-box JSON and basic V2Ray JSON into a minimal Clash/Mihomo provider.
     *
     * This deliberately supports only fields with a direct, unambiguous mapping. A URI or
     * sing-box object with an unsupported transport is rejected instead of being silently
     * flattened into a different connection. Clash YAML is reduced to its node provider section;
     * user-controlled runtime and control-plane sections never reach Mihomo.
     */
    fun normalizeForMihomo(input: String, parsed: ParsedSubscription = parse(input)): String =
        when (parsed.format) {
            SubscriptionFormat.CLASH_YAML -> sanitizeClashProvider(
                ClashSubscriptionDocument.unwrap(input),
            )
            SubscriptionFormat.URI_LIST -> renderClash(uriSpecs(uriPayload(input)))
            SubscriptionFormat.SING_BOX_JSON -> renderClash(
                singBoxSpecs(structuredPayload(input, SING_BOX_MARKER)),
            )
            SubscriptionFormat.V2RAY_JSON -> renderClash(
                v2RaySpecs(structuredPayload(input, V2RAY_MARKER)),
            )
        }

    /** Only actual node objects, never source control-plane sections, enter the saved provider. */
    internal fun prepareClashNodes(
        nodes: List<Map<String, Any?>>, materialized: Boolean,
    ): Pair<ParsedSubscription, String> {
        val metadata = clashMetadata(nodes)
        var emittedAnchor = false
        fun noteAnchor() { emittedAnchor = true }
        val payload = ClashYamlCodec.write(mapOf("proxies" to nodes), if (materialized) ::noteAnchor else null)
        if (emittedAnchor) {
            // A repeated child or an override may share collection objects. Expand actual
            // serialized aliases using the original bounded reader, then write independent data.
            val detached = ClashYamlCodec.nodes(ClashYamlCodec.read(payload))
            return clashMetadata(detached) to ClashYamlCodec.write(mapOf("proxies" to detached))
        }
        return metadata to payload
    }

    internal fun runtimeNodes(input: String): List<Map<String, Any?>> {
        val document = ClashSubscriptionDocument.unwrap(input)
        val root = ClashSubscriptionDocument.readRootWithKey(document, "proxies")
            ?: return ClashYamlCodec.nodes(ClashYamlCodec.read(normalizeForMihomo(input)))
        val nodes = ClashYamlCodec.nodes(root)
        if (nodes.any { it["name"]?.toString().isNullOrBlank() || it["type"]?.toString().isNullOrBlank() }) {
            throw SubscriptionImportException("节点缺少名称或协议类型")
        }
        return nodes
    }

    /**
     * A user-supplied Clash document is a provider, not a control-plane configuration. Strip
     * control/listener sections before it reaches Mihomo; otherwise an imported subscription
     * could turn on an external controller, LAN proxy port, script or remote rule provider.
     */
    private fun sanitizeClashProvider(input: String): String {
        // Resolve YAML aliases/merges before removing the control plane. Copy only actual node
        // objects, so a root setting disguised as an anchor cannot survive into the runtime.
        val nodes = ClashYamlCodec.nodes(ClashYamlCodec.read(input))
        return ClashYamlCodec.write(mapOf("proxies" to nodes))
    }

    /** Returns a structured document either as supplied or after one strict Base64 decode. */
    private fun structuredPayload(input: String, marker: Regex): String {
        val payload = documentText(input)
        if (marker.containsMatchIn(payload)) return payload
        val decoded = decodeBase64(payload)
        if (!marker.containsMatchIn(decoded)) {
            throw SubscriptionImportException("订阅结构与已识别格式不一致")
        }
        return decoded
    }

    private fun detectStructured(payload: String): ParsedSubscription? {
        // Providers occasionally put an UTF-8 BOM inside the Base64 envelope. Normalize it here
        // as well as at the public parse boundary so a valid first `proxies:`/`outbounds` key is
        // not mistaken for an opaque URI list.
        val document = documentText(payload)
        val clashRoot = ClashSubscriptionDocument.readRootWithKey(document, "proxies")
        if (clashRoot != null) {
            return clashMetadata(ClashYamlCodec.nodes(clashRoot))
        }

        if (document.startsWith("{") && SING_BOX_MARKER.containsMatchIn(document)) {
            val root = BoundedJsonReader.parseObject(document)
            val outbounds = jsonObjectList(root, "outbounds")
                ?: throw SubscriptionImportException("sing-box outbounds 结构无效")
            val looksLikeSingBox = outbounds.any { jsonString(it, "type") != null }
            val typeField = if (looksLikeSingBox) "type" else "protocol"
            val supported = if (looksLikeSingBox) SUPPORTED_STRUCTURED_TYPES else V2RAY_SUPPORTED_TYPES
            val nodes = outbounds.mapIndexedNotNull { index, outbound ->
                val type = jsonString(outbound, typeField)?.lowercase()?.takeIf { it in supported }
                    ?: return@mapIndexedNotNull null
                ParsedNode(jsonString(outbound, "tag")?.takeIf(String::isNotBlank) ?: "$type 节点 ${index + 1}", type)
            }
            return ParsedSubscription(
                if (looksLikeSingBox) SubscriptionFormat.SING_BOX_JSON else SubscriptionFormat.V2RAY_JSON,
                nodes.size, nodes.mapTo(sortedSetOf()) { it.protocol }, nodes,
            )
        }

        return null
    }

    private fun clashMetadata(nativeNodes: List<Map<String, Any?>>): ParsedSubscription {
        val nodes = nativeNodes.map { node ->
            val name = node["name"]?.toString()?.takeIf(String::isNotBlank)
                ?: throw SubscriptionImportException("节点缺少名称或协议类型")
            val protocol = node["type"]?.toString()?.lowercase(java.util.Locale.ROOT)?.takeIf(String::isNotBlank)
                ?: throw SubscriptionImportException("节点缺少名称或协议类型")
            // Native objects are retained by normalization; count the same objects rather than
            // applying the smaller URI-conversion allowlist. Native validation still gates use.
            ParsedNode(name, protocol)
        }
        return ParsedSubscription(
            format = SubscriptionFormat.CLASH_YAML,
            nodeCount = nodes.size,
            protocols = nodes.mapTo(sortedSetOf()) { it.protocol },
            nodes = nodes,
        )
    }

    /** Structured JSON accessors backed by [ClashYamlCodec], keeping parsing bounded and JVM-testable. */
    private fun jsonString(obj: Map<String, Any?>?, key: String): String? =
        obj?.get(key) as? String

    private fun jsonInt(obj: Map<String, Any?>?, key: String): Int? = when (val value = obj?.get(key)) {
        is Int -> value
        is Long -> value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        is Number -> {
            val asLong = value.toLong()
            asLong.takeIf { value.toDouble() == asLong.toDouble() && it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        }
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    private fun jsonBoolean(obj: Map<String, Any?>?, key: String): Boolean? = when (val value = obj?.get(key)) {
        is Boolean -> value
        is String -> when (value.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
        else -> null
    }

    @Suppress("UNCHECKED_CAST")
    private fun jsonObject(obj: Map<String, Any?>?, key: String): Map<String, Any?>? =
        obj?.get(key) as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun jsonObjectList(obj: Map<String, Any?>?, key: String): List<Map<String, Any?>>? {
        val list = obj?.get(key) as? List<*> ?: return null
        if (list.any { it !is Map<*, *> }) return null
        return list as List<Map<String, Any?>>
    }

    private fun splitUriAndFragment(value: String): Pair<String, String?> {
        val hash = value.indexOf('#')
        return if (hash < 0) value to null else value.substring(0, hash) to value.substring(hash + 1)
    }

    private fun splitHostPort(authority: String): Pair<String, Int?> {
        val trimmed = authority.trimEnd('/')
        val host: String
        val portText: String
        if (trimmed.startsWith('[')) {
            val closing = trimmed.indexOf(']')
            if (closing <= 1 || trimmed.getOrNull(closing + 1) != ':') return "" to null
            host = trimmed.substring(1, closing)
            portText = trimmed.substring(closing + 2)
        } else {
            val separator = trimmed.lastIndexOf(':')
            if (separator <= 0) return "" to null
            host = trimmed.substring(0, separator)
            portText = trimmed.substring(separator + 1)
        }
        val port = portText.toIntOrNull()?.takeIf { it in 1..65535 }
        return host to port
    }

    private fun decodeBase64(payload: String): String {
        return try {
            documentText(decodeWholeSubscriptionEnvelope(payload))
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw SubscriptionImportException("订阅文本不是有效 UTF-8")
        } catch (_: IllegalArgumentException) {
            throw SubscriptionImportException("订阅既不是配置，也不是有效的 Base64 节点列表")
        }
    }

    private fun documentText(value: String): String = value.trim().removePrefix("\uFEFF").trimStart()

    private fun uriPayload(input: String): String {
        val payload = documentText(input)
        return if (':' in payload && payload.lineSequence().any(::looksLikeProxyUri)) payload else decodeBase64(payload)
    }

    private data class YamlScalar(val value: String, val quoted: Boolean = true)

    private data class ProxySpec(
        val name: String,
        val type: String,
        val fields: LinkedHashMap<String, YamlScalar> = linkedMapOf(),
        val nested: LinkedHashMap<String, LinkedHashMap<String, YamlScalar>> = linkedMapOf(),
    )

    private fun uriSpecs(payload: String): List<ProxySpec> = payload.lineSequence()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map(::parseUriSpec)
        .toList()
        .also { if (it.isEmpty()) throw SubscriptionImportException("未识别到可转换的节点协议") }

    private fun parseUriSpec(value: String): ProxySpec {
        val (base, rawFragment) = splitUriAndFragment(value)
        val uri = runCatching { URI(base) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()?.takeIf { it in SUPPORTED_URI_SCHEMES }
            ?: throw SubscriptionImportException("订阅包含暂不支持的节点协议，未导入任何节点")
        if (scheme == "vmess") return parseVmess(value)
        if (scheme == "ssr") return parseShadowsocksR(value)
        val name = decodePart(rawFragment).ifBlank { "$scheme 节点" }
        if (scheme == "ss") return parseShadowsocks(value, name)
        val authority = uri.rawAuthority.orEmpty()
        // java.net.URI reports no user-info, host or port at all for underscore host names and for
        // Hysteria2 port hopping, although the authority itself is complete.
        val userInfo = uri.rawUserInfo ?: authority.substringBeforeLast('@', "").takeIf { uri.host == null }
        val endpoint = authority.substringAfterLast('@')
        val hopping = if (scheme in HYSTERIA2_SCHEMES) endpoint.substringAfterLast(':').takeIf(PORT_HOPPING::matches) else null
        val host = uri.host?.removeSurrounding("[", "]") ?: endpoint.substringBefore(':')
            .takeIf(String::isNotBlank)
            ?: throw SubscriptionImportException("节点缺少服务器地址")
        val port = when {
            uri.port != -1 -> uri.port
            hopping != null -> hopping.takeWhile(Char::isDigit).toIntOrNull()
            scheme in HYSTERIA2_SCHEMES && ':' !in endpoint.substringAfterLast(']') -> 443
            uri.host == null -> splitHostPort(endpoint).second
            else -> null
        }?.takeIf { it in 1..65535 }
            ?: throw SubscriptionImportException("$name 缺少端口")
        val query = queryMap(uri.rawQuery)
        return when (scheme) {
            "vless" -> ProxySpec(name, "vless").apply {
                fields["server"] = YamlScalar(host)
                fields["port"] = YamlScalar(port.toString(), quoted = false)
                val uuid = decodePart(userInfo).substringBefore(':')
                if (uuid.isBlank()) throw SubscriptionImportException("$name 缺少 UUID")
                fields["uuid"] = YamlScalar(uuid)
                addCommonTls(query)
                addTransport(query)
                query["encryption"]?.takeUnless { it.isBlank() || it == "none" }?.let { fields["encryption"] = YamlScalar(it) }
                query["flow"]?.let { fields["flow"] = YamlScalar(it) }
            }
            "trojan" -> ProxySpec(name, "trojan").apply {
                fields["server"] = YamlScalar(host)
                fields["port"] = YamlScalar(port.toString(), quoted = false)
                val password = decodePart(userInfo)
                if (password.isBlank()) throw SubscriptionImportException("$name 缺少密码")
                fields["password"] = YamlScalar(password)
                addCommonTls(query)
                addTransport(query)
            }
            "hysteria", "hysteria2", "hy2" -> ProxySpec(name, if (scheme == "hysteria") "hysteria" else "hysteria2").apply {
                fields["server"] = YamlScalar(host)
                fields["port"] = YamlScalar(port.toString(), quoted = false)
                fields["password"] = YamlScalar(if (scheme == "hysteria") decodePart(userInfo).substringAfter(':') else decodePart(userInfo))
                query["sni"]?.let { fields["sni"] = YamlScalar(it) }
                addInsecure(query)
                query["obfs"]?.let { fields["obfs"] = YamlScalar(it) }
                query["obfs-password"]?.let { fields["obfs-password"] = YamlScalar(it) }
                if (scheme != "hysteria") {
                    (hopping ?: query["mport"]?.takeIf(PORT_HOPPING::matches))?.let { fields["ports"] = YamlScalar(it) }
                }
            }
            "tuic" -> ProxySpec(name, "tuic").apply {
                fields["server"] = YamlScalar(host)
                fields["port"] = YamlScalar(port.toString(), quoted = false)
                val credentials = userInfo.orEmpty().split(':', limit = 2).map { decodePart(it) }
                if (credentials.size != 2 || credentials.any(String::isBlank)) throw SubscriptionImportException("TUIC 节点缺少 UUID 或密码")
                fields["uuid"] = YamlScalar(credentials[0])
                fields["password"] = YamlScalar(credentials[1])
                query["sni"]?.let { fields["sni"] = YamlScalar(it) }
                query["congestion_control"]?.let { fields["congestion-controller"] = YamlScalar(it) }
                query["udp_relay_mode"]?.let { fields["udp-relay-mode"] = YamlScalar(it) }
                addInsecure(query)
            }
            "socks", "socks5", "http" -> ProxySpec(name, if (scheme == "http") "http" else "socks5").apply {
                fields["server"] = YamlScalar(host)
                fields["port"] = YamlScalar(port.toString(), quoted = false)
                // `socks://` links commonly carry Base64(user:password) as a single component.
                val login = userInfo.orEmpty().let { raw ->
                    raw.takeIf { ':' !in it }?.let(::decodeBase64Component)?.takeIf { ':' in it && it.none(Char::isISOControl) } ?: raw
                }
                val credentials = login.split(':', limit = 2).map { if (login == userInfo) decodePart(it) else it }
                credentials.firstOrNull()?.takeIf(String::isNotBlank)?.let { fields["username"] = YamlScalar(it) }
                credentials.getOrNull(1)?.takeIf(String::isNotBlank)?.let { fields["password"] = YamlScalar(it) }
            }
            "anytls" -> ProxySpec(name, "anytls").apply {
                fields["server"] = YamlScalar(host)
                fields["port"] = YamlScalar(port.toString(), quoted = false)
                val password = decodePart(userInfo)
                if (password.isBlank()) throw SubscriptionImportException("AnyTLS 节点缺少密码")
                fields["password"] = YamlScalar(password)
                addCommonTls(query)
            }
            "wireguard" -> throw SubscriptionImportException("WireGuard URI 需要私钥与地址字段，当前请导入 Clash YAML")
            else -> throw SubscriptionImportException("暂不支持将 $scheme URI 转换为 Mihomo")
        }
    }

    private fun parseVmess(value: String): ProxySpec {
        val encoded = value.substringAfter("://").substringBefore('#')
        val rawJson = decodeBase64Component(encoded) ?: throw SubscriptionImportException("VMess 节点参数不是有效 Base64 JSON")
        val json = runCatching { BoundedJsonReader.parseObject(rawJson) }
            .getOrElse { throw SubscriptionImportException("VMess 节点参数不是有效 Base64 JSON") }
        val name = decodePart(value.substringAfter('#', "")).ifBlank {
            jsonString(json, "ps").orEmpty().ifBlank { "vmess 节点" }
        }
        val host = jsonString(json, "add")?.takeIf(String::isNotBlank)
            ?: throw SubscriptionImportException("$name 缺少服务器地址")
        val port = jsonInt(json, "port")?.takeIf { it in 1..65535 }
            ?: throw SubscriptionImportException("$name 缺少端口")
        return ProxySpec(name, "vmess").apply {
            fields["server"] = YamlScalar(host)
            fields["port"] = YamlScalar(port.toString(), quoted = false)
            val uuid = jsonString(json, "id").orEmpty()
            if (uuid.isBlank()) throw SubscriptionImportException("$name 缺少 UUID")
            fields["uuid"] = YamlScalar(uuid)
            addVmessOptions(jsonInt(json, "aid"), jsonString(json, "scy"))
            jsonString(json, "tls")?.takeIf(String::isNotBlank)?.let {
                fields["tls"] = YamlScalar(it.equals("tls", true).toString(), quoted = false)
            }
            jsonString(json, "sni")?.takeIf(String::isNotBlank)?.let { fields[serverNameKey] = YamlScalar(it) }
            if (jsonBoolean(json, "allowInsecure") == true || jsonInt(json, "allowInsecure") == 1) allowInsecure()
            jsonString(json, "net")?.takeIf(String::isNotBlank)?.lowercase()?.let { network ->
                fields["network"] = YamlScalar(network)
                if (network == "ws") {
                    val ws = linkedMapOf<String, YamlScalar>()
                    jsonString(json, "path")?.takeIf(String::isNotBlank)?.let { ws["path"] = YamlScalar(it) }
                    jsonString(json, "host")?.let(::yamlHostHeader)?.let { ws["headers"] = YamlScalar(it, quoted = false) }
                    if (ws.isNotEmpty()) nested["ws-opts"] = ws
                } else if (network == "grpc") {
                    jsonString(json, "path")?.takeIf(String::isNotBlank)?.let {
                        nested["grpc-opts"] = linkedMapOf("grpc-service-name" to YamlScalar(it))
                    }
                }
            }
        }
    }

    private fun parseShadowsocks(value: String, name: String): ProxySpec {
        val beforeFragment = value.substringAfter("://").substringBefore('#')
        val rawQuery = beforeFragment.substringAfter('?', "")
        if (queryMap(rawQuery).keys.any { it.equals("plugin", ignoreCase = true) }) {
            throw SubscriptionImportException("暂不支持带 plugin 参数的 Shadowsocks URI，请导入 Clash YAML")
        }
        val body = beforeFragment.substringBefore('?')
        val credentials: String
        val authority: String
        val bodyAt = body.lastIndexOf('@')
        if (bodyAt >= 0) {
            val rawUserInfo = body.substring(0, bodyAt)
            authority = body.substring(bodyAt + 1)
            credentials = if (':' in rawUserInfo) {
                decodePart(rawUserInfo)
            } else {
                decodeBase64Component(rawUserInfo) ?: decodePart(rawUserInfo)
            }
        } else {
            val decoded = decodeBase64Component(body) ?: body
            val decodedAt = decoded.lastIndexOf('@')
            if (decodedAt < 0) throw SubscriptionImportException("$name 缺少加密方式或密码")
            credentials = decoded.substring(0, decodedAt)
            authority = decoded.substring(decodedAt + 1)
        }
        val (host, port) = splitHostPort(authority)
        if (host.isBlank()) throw SubscriptionImportException("$name 缺少服务器地址")
        if (port == null) throw SubscriptionImportException("$name 缺少端口")
        val separator = credentials.indexOf(':')
        if (separator <= 0) throw SubscriptionImportException("$name 缺少加密方式或密码")
        if (credentials.substringAfter(':').isBlank()) throw SubscriptionImportException("$name 缺少密码")
        return ProxySpec(name, "ss").apply {
            fields["server"] = YamlScalar(host)
            fields["port"] = YamlScalar(port.toString(), quoted = false)
            fields["cipher"] = YamlScalar(credentials.substringBefore(':'))
            fields["password"] = YamlScalar(credentials.substringAfter(':'))
        }
    }

    private fun decodeBase64Component(encoded: String): String? = runCatching {
        // Some generators percent-encode the padding of an otherwise ordinary Base64 component.
        decodeSubscriptionEnvelope(decodePart(encoded))
    }.getOrNull()

    private fun parseShadowsocksR(value: String): ProxySpec {
        val encoded = value.substringAfter("://").substringBefore('#')
        val decoded = decodeBase64Component(encoded) ?: throw SubscriptionImportException("SSR 节点参数不是有效 Base64")
        val main = decoded.substringBefore("/?")
        val parts = main.split(':', limit = 6)
        if (parts.size != 6) throw SubscriptionImportException("SSR 节点字段不完整")
        val host = parts[0].takeIf(String::isNotBlank)
            ?: throw SubscriptionImportException("SSR 节点缺少服务器地址")
        val port = parts[1].toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw SubscriptionImportException("SSR 节点缺少端口")
        // The format Base64-encodes every query value; keep a plain value written by a lax generator.
        val query = queryMap(decoded.substringAfter("/?", ""))
            .mapValues { (_, value) -> decodeBase64Component(value.replace(' ', '+')) ?: value }
        val name = query["remarks"]?.takeIf(String::isNotBlank) ?: "ssr 节点"
        return ProxySpec(name, "ssr").apply {
            fields["server"] = YamlScalar(host)
            fields["port"] = YamlScalar(port.toString(), quoted = false)
            fields["protocol"] = YamlScalar(parts[2])
            fields["cipher"] = YamlScalar(parts[3])
            fields["obfs"] = YamlScalar(parts[4])
            fields["password"] = YamlScalar(decodeBase64Component(parts[5]) ?: parts[5])
            query["protoparam"]?.takeIf(String::isNotBlank)?.let { fields["protocol-param"] = YamlScalar(it) }
            query["obfsparam"]?.takeIf(String::isNotBlank)?.let { fields["obfs-param"] = YamlScalar(it) }
        }
    }

    private fun singBoxSpecs(payload: String): List<ProxySpec> {
        val root = BoundedJsonReader.parseObject(payload)
        val outbounds = jsonObjectList(root, "outbounds")
            ?: throw SubscriptionImportException("sing-box outbounds 结构无效")
        val specs = buildList {
            outbounds.forEachIndexed { index, outbound ->
                val type = jsonString(outbound, "type").orEmpty().lowercase()
                val name = jsonString(outbound, "tag").orEmpty().ifBlank { "$type 节点 ${index + 1}" }
                if (type in setOf("direct", "block", "dns", "selector", "urltest", "fallback", "group")) return@forEachIndexed
                add(parseSingBoxOutbound(outbound, type, name))
            }
        }
        if (specs.isEmpty()) throw SubscriptionImportException("sing-box 中没有可转换的代理出站")
        return specs
    }

    private fun v2RaySpecs(payload: String): List<ProxySpec> {
        val root = BoundedJsonReader.parseObject(payload)
        val outbounds = jsonObjectList(root, "outbounds")
            ?: throw SubscriptionImportException("V2Ray outbounds 结构无效")
        val specs = buildList {
            outbounds.forEachIndexed { index, outbound ->
                val protocol = jsonString(outbound, "protocol").orEmpty().lowercase()
                if (protocol in setOf("freedom", "blackhole", "dns", "loopback")) return@forEachIndexed
                val name = jsonString(outbound, "tag").orEmpty().ifBlank { "$protocol 节点 ${index + 1}" }
                add(parseV2RayOutbound(outbound, protocol, name))
            }
        }
        if (specs.isEmpty()) throw SubscriptionImportException("V2Ray 中没有可转换的代理出站")
        return specs
    }

    private fun parseV2RayOutbound(outbound: Map<String, Any?>, protocol: String, name: String): ProxySpec {
        val mappedType = when (protocol) {
            "shadowsocks" -> "ss"
            "socks" -> "socks5"
            "vmess", "vless", "trojan", "http" -> protocol
            else -> throw SubscriptionImportException("V2Ray $protocol 出站暂不支持安全转换")
        }
        val settings = jsonObject(outbound, "settings")
            ?: throw SubscriptionImportException("$name 缺少 V2Ray settings")
        val servers = when (protocol) {
            "vmess", "vless" -> jsonObjectList(settings, "vnext")
            "trojan", "shadowsocks", "socks", "http" -> jsonObjectList(settings, "servers")
            else -> null
        }.orEmpty()
        if (servers.size > 1) throw SubscriptionImportException("V2Ray 配置含多个服务器或用户，请分别导出节点链接")
        val serverObject = servers.singleOrNull() ?: throw SubscriptionImportException("$name 缺少服务器列表")
        val users = jsonObjectList(serverObject, "users").orEmpty()
        if (users.size > 1) throw SubscriptionImportException("V2Ray 配置含多个服务器或用户，请分别导出节点链接")
        val stream = jsonObject(outbound, "streamSettings")
        val network = jsonString(stream, "network")
        val security = jsonString(stream, "security")
        val tcpHeader = jsonObject(jsonObject(stream, "tcpSettings"), "header")
        if (network != null && network !in setOf("tcp", "ws", "grpc") ||
            security != null && security !in setOf("none", "tls", "reality") ||
            tcpHeader != null && jsonString(tcpHeader, "type") !in setOf(null, "none")) {
            throw SubscriptionImportException("该 V2Ray 传输方式暂不支持，请导出 Clash YAML 或节点链接")
        }
        val host = jsonString(serverObject, "address")?.takeIf(String::isNotBlank)
            ?: throw SubscriptionImportException("$name 缺少服务器地址")
        val port = jsonInt(serverObject, "port")?.takeIf { it in 1..65535 }
            ?: throw SubscriptionImportException("$name 缺少端口")
        return ProxySpec(name, mappedType).apply {
            fields["server"] = YamlScalar(host)
            fields["port"] = YamlScalar(port.toString(), quoted = false)
            val user = users.singleOrNull()
            when (mappedType) {
                "vmess", "vless" -> {
                    val uuid = jsonString(user, "id").orEmpty()
                    if (uuid.isBlank()) throw SubscriptionImportException("$name 缺少 UUID")
                    fields["uuid"] = YamlScalar(uuid)
                    if (mappedType == "vmess") {
                        addVmessOptions(jsonInt(user, "alterId"), jsonString(user, "security"))
                    } else {
                        jsonString(user, "encryption")?.let { fields["encryption"] = YamlScalar(it) }
                        jsonString(user, "flow")?.let { fields["flow"] = YamlScalar(it) }
                    }
                }
                "trojan" -> {
                    val password = (jsonString(serverObject, "password") ?: jsonString(user, "password")).orEmpty()
                    if (password.isBlank()) throw SubscriptionImportException("$name 缺少密码")
                    fields["password"] = YamlScalar(password)
                }
                "ss" -> {
                    val cipher = jsonString(serverObject, "method").orEmpty()
                    val password = jsonString(serverObject, "password").orEmpty()
                    if (cipher.isBlank() || password.isBlank()) throw SubscriptionImportException("$name 缺少加密方式或密码")
                    fields["cipher"] = YamlScalar(cipher)
                    fields["password"] = YamlScalar(password)
                }
                "socks5", "http" -> {
                    jsonString(user, "user")?.let { fields["username"] = YamlScalar(it) }
                    jsonString(user, "pass")?.let { fields["password"] = YamlScalar(it) }
                }
            }
            network?.let { fields["network"] = YamlScalar(it) }
            if (security == "tls" || security == "reality") {
                fields["tls"] = YamlScalar("true", quoted = false)
                val tls = jsonObject(stream, "tlsSettings")
                jsonString(tls, "serverName")?.let { fields[serverNameKey] = YamlScalar(it) }
                jsonString(tls, "fingerprint")?.let { fields["client-fingerprint"] = YamlScalar(it) }
                if (jsonBoolean(tls, "allowInsecure") == true) allowInsecure()
                if (security == "reality") {
                    val reality = jsonObject(stream, "realitySettings")
                    jsonString(reality, "serverName")?.let { fields[serverNameKey] = YamlScalar(it) }
                    jsonString(reality, "fingerprint")?.let { fields["client-fingerprint"] = YamlScalar(it) }
                    val realityOpts = nested.getOrPut("reality-opts") { linkedMapOf() }
                    jsonString(reality, "publicKey")?.let { realityOpts["public-key"] = YamlScalar(it) }
                    jsonString(reality, "shortId")?.let { realityOpts["short-id"] = YamlScalar(it) }
                }
            }
            if (network == "ws") {
                val ws = jsonObject(stream, "wsSettings")
                val wsOpts = nested.getOrPut("ws-opts") { linkedMapOf() }
                jsonString(ws, "path")?.let { wsOpts["path"] = YamlScalar(it) }
                jsonObject(ws, "headers")?.let { headers ->
                    hostHeader(headers)?.let(::yamlHostHeader)?.let { wsOpts["headers"] = YamlScalar(it, quoted = false) }
                }
            } else if (network == "grpc") {
                val grpc = jsonObject(stream, "grpcSettings")
                jsonString(grpc, "serviceName")?.let {
                    nested.getOrPut("grpc-opts") { linkedMapOf() }["grpc-service-name"] = YamlScalar(it)
                }
            }
        }
    }

    private fun parseSingBoxOutbound(outbound: Map<String, Any?>, type: String, name: String): ProxySpec {
        val mappedType = when (type) {
            "shadowsocks" -> "ss"
            "hysteria2" -> "hysteria2"
            "vless", "vmess", "trojan", "tuic", "socks", "http" -> if (type == "socks") "socks5" else type
            else -> throw SubscriptionImportException("sing-box $type 出站暂不支持安全转换")
        }
        fun required(field: String): String = jsonString(outbound, field)?.takeIf(String::isNotBlank)
            ?: throw SubscriptionImportException("JSON 出站缺少必要的认证字段，未导入任何节点")
        return ProxySpec(name, mappedType).apply {
            val host = jsonString(outbound, "server")?.takeIf(String::isNotBlank)
                ?: throw SubscriptionImportException("$name 缺少服务器地址")
            val port = jsonInt(outbound, "server_port")?.takeIf { it in 1..65535 }
                ?: throw SubscriptionImportException("$name 缺少端口")
            fields["server"] = YamlScalar(host)
            fields["port"] = YamlScalar(port.toString(), quoted = false)
            when (mappedType) {
                "vless", "vmess" -> {
                    fields["uuid"] = YamlScalar(required("uuid"))
                    if (mappedType == "vmess") {
                        addVmessOptions(jsonInt(outbound, "alter_id"), jsonString(outbound, "security"))
                    } else {
                        jsonString(outbound, "flow")?.takeIf(String::isNotBlank)?.let { fields["flow"] = YamlScalar(it) }
                    }
                }
                "trojan" -> fields["password"] = YamlScalar(required("password"))
                "tuic" -> {
                    fields["uuid"] = YamlScalar(required("uuid"))
                    fields["password"] = YamlScalar(required("password"))
                    jsonString(outbound, "congestion_control")?.let { fields["congestion-controller"] = YamlScalar(it) }
                    jsonString(outbound, "udp_relay_mode")?.let { fields["udp-relay-mode"] = YamlScalar(it) }
                }
                "ss" -> {
                    fields["cipher"] = YamlScalar(required("method"))
                    fields["password"] = YamlScalar(required("password"))
                }
                "hysteria2" -> {
                    fields["password"] = YamlScalar(required("password"))
                    jsonObject(outbound, "obfs")?.let { obfs ->
                        jsonString(obfs, "type")?.let { fields["obfs"] = YamlScalar(it) }
                        jsonString(obfs, "password")?.let { fields["obfs-password"] = YamlScalar(it) }
                    }
                }
                "socks5", "http" -> {
                    jsonString(outbound, "username")?.takeIf(String::isNotBlank)?.let { fields["username"] = YamlScalar(it) }
                    jsonString(outbound, "password")?.takeIf(String::isNotBlank)?.let { fields["password"] = YamlScalar(it) }
                }
            }
            val tls = jsonObject(outbound, "tls")
            if (jsonBoolean(tls, "enabled") == true) {
                fields["tls"] = YamlScalar("true", quoted = false)
                jsonString(tls, "server_name")?.takeIf(String::isNotBlank)?.let { fields[serverNameKey] = YamlScalar(it) }
                if (jsonBoolean(tls, "insecure") == true) allowInsecure()
                jsonObject(tls, "utls")?.takeUnless { jsonBoolean(it, "enabled") == false }?.let { utls ->
                    fields["client-fingerprint"] = YamlScalar(jsonString(utls, "fingerprint")?.takeIf(String::isNotBlank) ?: DEFAULT_FINGERPRINT)
                }
                jsonObject(tls, "reality")?.takeUnless { jsonBoolean(it, "enabled") == false }?.let { reality ->
                    val realityOpts = nested.getOrPut("reality-opts") { linkedMapOf() }
                    jsonString(reality, "public_key")?.takeIf(String::isNotBlank)?.let {
                        realityOpts["public-key"] = YamlScalar(it)
                    }
                    jsonString(reality, "short_id")?.takeIf(String::isNotBlank)?.let {
                        realityOpts["short-id"] = YamlScalar(it)
                    }
                }
            }
            val transport = jsonObject(outbound, "transport")
            val transportType = jsonString(transport, "type")
            if (transport != null && transportType !in setOf("ws", "grpc")) {
                throw SubscriptionImportException("该 sing-box 传输方式暂不支持，请导出 Clash YAML 或节点链接")
            }
            if (transportType == "ws") {
                fields["network"] = YamlScalar("ws")
                val ws = linkedMapOf<String, YamlScalar>()
                jsonString(transport, "path")?.takeIf(String::isNotBlank)?.let { ws["path"] = YamlScalar(it) }
                jsonObject(transport, "headers")?.let { headers ->
                    hostHeader(headers)?.let(::yamlHostHeader)?.let { ws["headers"] = YamlScalar(it, quoted = false) }
                }
                if (ws.isNotEmpty()) nested["ws-opts"] = ws
            } else if (transportType == "grpc") {
                fields["network"] = YamlScalar("grpc")
                jsonString(transport, "service_name")?.let {
                    nested.getOrPut("grpc-opts") { linkedMapOf() }["grpc-service-name"] = YamlScalar(it)
                }
            }
        }
    }

    // Mihomo requires both VMess fields even when the source format makes them optional.
    private fun ProxySpec.addVmessOptions(alterId: Int?, cipher: String?) {
        fields["alterId"] = YamlScalar((alterId ?: 0).toString(), quoted = false)
        fields["cipher"] = YamlScalar(cipher?.takeIf(String::isNotBlank) ?: "auto")
    }

    // The core adapters do not treat the two keys as aliases.
    private val ProxySpec.serverNameKey: String
        get() = when (type) {
            "http", "trojan", "anytls", "tuic", "hysteria2" -> "sni"
            else -> "servername"
        }

    private fun ProxySpec.allowInsecure() { fields["skip-cert-verify"] = YamlScalar("true", quoted = false) }

    private fun ProxySpec.addInsecure(query: Map<String, String>) {
        val flag = INSECURE_KEYS.firstNotNullOfOrNull(query::get) ?: return
        if (flag == "1" || flag.equals("true", true)) allowInsecure()
    }

    private fun ProxySpec.addCommonTls(query: Map<String, String>) {
        addInsecure(query)
        query["security"]?.takeIf { it == "tls" || it == "reality" }?.let {
            fields["tls"] = YamlScalar("true", quoted = false)
        }
        query["sni"]?.let { fields[serverNameKey] = YamlScalar(it) }
        query["fp"]?.takeIf(String::isNotBlank)?.let { fields["client-fingerprint"] = YamlScalar(it) }
        query["pbk"]?.let { nested.getOrPut("reality-opts") { linkedMapOf() }["public-key"] = YamlScalar(it) }
        query["sid"]?.let { nested.getOrPut("reality-opts") { linkedMapOf() }["short-id"] = YamlScalar(it) }
    }

    private fun ProxySpec.addTransport(query: Map<String, String>) {
        val network = query["type"] ?: query["network"] ?: return
        fields["network"] = YamlScalar(network)
        when (network) {
            "ws" -> {
                val ws = nested.getOrPut("ws-opts") { linkedMapOf() }
                query["path"]?.let { ws["path"] = YamlScalar(it) }
                query["host"]?.let(::yamlHostHeader)?.let { ws["headers"] = YamlScalar(it, quoted = false) }
            }
            "grpc" -> query["serviceName"]?.let {
                nested.getOrPut("grpc-opts") { linkedMapOf() }["grpc-service-name"] = YamlScalar(it)
            }
        }
    }

    private fun renderClash(specs: List<ProxySpec>): String = buildString {
        appendLine("proxies:")
        specs.forEach { spec ->
            // The core relays UDP only for nodes that ask for it. Without this flag calls, games and
            // QUIC are refused, or leave directly instead of through the node.
            if (spec.type in UDP_OPT_IN_TYPES) spec.fields["udp"] = YamlScalar("true", quoted = false)
            // REALITY handshakes are impossible without a uTLS fingerprint.
            if ("reality-opts" in spec.nested) spec.fields.getOrPut("client-fingerprint") { YamlScalar(DEFAULT_FINGERPRINT) }
            appendLine("  - name: ${yamlQuote(spec.name)}")
            appendLine("    type: ${spec.type}")
            spec.fields.forEach { (key, value) ->
                appendLine("    $key: ${renderScalar(value)}")
            }
            spec.nested.forEach { (key, values) ->
                appendLine("    $key:")
                values.forEach { (nestedKey, value) ->
                    appendLine("      $nestedKey: ${renderScalar(value)}")
                }
            }
        }
    }

    private fun renderScalar(value: YamlScalar): String =
        if (value.quoted) yamlQuote(value.value) else value.value

    private fun hostHeader(headers: Map<String, Any?>): String? = (headers["Host"] ?: headers.entries.firstOrNull { it.key.equals("Host", ignoreCase = true) }?.value) as? String

    private fun yamlHostHeader(value: String): String? {
        if (!canWriteYamlHost(value)) return null
        return "{Host: ${yamlQuote(value)}}"
    }

    private fun yamlQuote(value: String): String {
        val safe = value.filter {
            it == '\t' || (it >= ' ' && it != '\u007f' && it != '\u0085' && it != '\u2028' && it != '\u2029')
        }
        return "'${safe.replace("'", "''")}'"
    }

    private fun queryMap(rawQuery: String?): Map<String, String> =
        readSubscriptionQuery(rawQuery, { decodePart(it, form = true) }, { decodePart(it, form = true) })

    // URI user-info, fragment and query values are optional Java platform types. Do not let
    // Kotlin insert a null assertion before decoding anonymous HTTP/SOCKS or unnamed nodes.
    private fun decodePart(value: String?, form: Boolean = false): String {
        val raw = value.orEmpty()
        if ('%' !in raw && (!form || '+' !in raw)) return raw
        return runCatching {
            URLDecoder.decode(if (form) raw else raw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
    }

    private fun looksLikeProxyUri(line: String): Boolean = proxyScheme(line.trim()) != null

    internal fun rejectHtml(payload: String) {
        if (looksLikeHtml(payload)) {
            throw SubscriptionImportException("订阅地址返回的是网页，不是节点配置；请复制完整的 Clash 订阅链接")
        }
    }

    private fun looksLikeHtml(payload: String): Boolean {
        if (!payload.startsWith('<')) return false
        val prefix = payload.take(512).lowercase()
        return prefix.startsWith("<!doctype html") ||
            prefix.startsWith("<html") ||
            "<html" in prefix
    }

    private fun proxyScheme(value: String): String? {
        val (base, _) = splitUriAndFragment(value)
        val scheme = runCatching { URI(base).scheme?.lowercase() }.getOrNull() ?: return null
        return scheme.takeIf { it in SUPPORTED_URI_SCHEMES }
    }

    private companion object {
        const val DEFAULT_FINGERPRINT = "chrome"
        val HYSTERIA2_SCHEMES = setOf("hy2", "hysteria2")
        val PORT_HOPPING = Regex("[0-9]{1,5}(?:-[0-9]{1,5}|(?:-[0-9]{1,5})?(?:,[0-9]{1,5}(?:-[0-9]{1,5})?)+)")
        val INSECURE_KEYS = listOf("allowInsecure", "allow_insecure", "insecure", "skip-cert-verify")
        val UDP_OPT_IN_TYPES = setOf("ss", "ssr", "vmess", "vless", "trojan", "anytls")
        val SUPPORTED_URI_SCHEMES = setOf(
            "ss",
            "ssr",
            "socks",
            "socks5",
            "http",
            "anytls",
            "vmess",
            "vless",
            "trojan",
            "hysteria",
            "hysteria2",
            "hy2",
            "tuic",
            "wireguard",
        )
        val SUPPORTED_STRUCTURED_TYPES = SUPPORTED_URI_SCHEMES + setOf(
            "shadowsocks",
            "socks5",
            "http",
            "anytls",
            "openvpn",
        )
        val SING_BOX_MARKER = Regex(""""outbounds"\s*:""", RegexOption.IGNORE_CASE)
        val V2RAY_MARKER = SING_BOX_MARKER
        val V2RAY_SUPPORTED_TYPES = setOf("vmess", "vless", "trojan", "shadowsocks", "socks", "http")
    }
}

internal fun canWriteYamlHost(value: String): Boolean = value.isNotBlank() && value.none { char ->
    char.isISOControl() || char == '\u2028' || char == '\u2029' || char == '{' || char == '}'
}

/** Strict, bounded RFC 8259 JSON parser (pure JVM, supports `\/` and `\uXXXX` escapes). */
internal class BoundedJsonReader private constructor(private val input: String) {
    private var index = 0
    private var remaining = MAX_NODES

    private fun fail(): Nothing = throw SubscriptionImportException("JSON 配置格式无效或超过安全解析限制")

    private fun skipWhitespace() {
        while (index < input.length) {
            when (input[index]) {
                ' ', '\t', '\r', '\n' -> index++
                else -> return
            }
        }
    }

    private fun readRootObject(): Map<String, Any?> {
        skipWhitespace()
        if (index >= input.length || input[index] != '{') fail()
        val result = readObject(0)
        skipWhitespace()
        if (index != input.length) fail()
        return result
    }

    private fun readValue(depth: Int): Any? {
        if (depth > MAX_DEPTH || --remaining < 0) fail()
        skipWhitespace()
        if (index >= input.length) fail()
        return when (input[index]) {
            '{' -> readObject(depth + 1)
            '[' -> readArray(depth + 1)
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            '-', in '0'..'9' -> readNumber()
            else -> fail()
        }
    }

    private fun readObject(depth: Int): Map<String, Any?> {
        index++ // '{'
        val result = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (index < input.length && input[index] == '}') {
            index++
            return result
        }
        while (true) {
            skipWhitespace()
            if (index >= input.length || input[index] != '"') fail()
            val key = readString()
            skipWhitespace()
            if (index >= input.length || input[index] != ':') fail()
            index++
            if (key in result) fail()
            result[key] = readValue(depth)
            skipWhitespace()
            if (index >= input.length) fail()
            when (input[index]) {
                ',' -> index++
                '}' -> {
                    index++
                    return result
                }
                else -> fail()
            }
        }
    }

    private fun readArray(depth: Int): List<Any?> {
        index++ // '['
        val result = ArrayList<Any?>()
        skipWhitespace()
        if (index < input.length && input[index] == ']') {
            index++
            return result
        }
        while (true) {
            result.add(readValue(depth))
            skipWhitespace()
            if (index >= input.length) fail()
            when (input[index]) {
                ',' -> index++
                ']' -> {
                    index++
                    return result
                }
                else -> fail()
            }
        }
    }

    private fun readString(): String {
        index++ // '"'
        val start = index
        while (index < input.length) {
            val ch = input[index]
            if (ch == '"') return input.substring(start, index++)
            if (ch == '\\' || ch in '\uD800'..'\uDFFF') break
            if (ch < ' ') fail()
            index++
        }
        val out = StringBuilder().append(input, start, index)
        while (index < input.length) {
            val ch = input[index++]
            when {
                ch == '"' -> return checkedJsonString(out)
                ch == '\\' -> {
                    if (index >= input.length) fail()
                    when (val esc = input[index++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > input.length) fail()
                            var code = 0
                            repeat(4) {
                                val digit = hexValue(input[index++])
                                if (digit < 0) fail()
                                code = (code shl 4) or digit
                            }
                            out.append(code.toChar())
                        }
                        else -> fail()
                    }
                }
                ch < ' ' -> fail()
                else -> out.append(ch)
            }
        }
        fail()
    }

    // A lone escaped surrogate must not turn into a replacement character during UTF-8 storage.
    private fun checkedJsonString(out: StringBuilder): String {
        var offset = 0
        while (offset < out.length) {
            val ch = out[offset++]
            if (ch.isHighSurrogate()) {
                if (offset == out.length || !out[offset++].isLowSurrogate()) fail()
            } else if (ch.isLowSurrogate()) fail()
        }
        return out.toString()
    }

    private fun readLiteral(token: String, value: Any?): Any? {
        if (!input.regionMatches(index, token, 0, token.length)) fail()
        index += token.length
        return value
    }

    private fun readNumber(): Number {
        val start = index
        if (input[index] == '-') index++
        if (index >= input.length) fail()
        if (input[index] == '0') {
            index++
        } else if (input[index] in '1'..'9') {
            while (index < input.length && input[index] in '0'..'9') index++
        } else {
            fail()
        }
        var floating = false
        if (index < input.length && input[index] == '.') {
            floating = true
            index++
            if (index >= input.length || input[index] !in '0'..'9') fail()
            while (index < input.length && input[index] in '0'..'9') index++
        }
        if (index < input.length && (input[index] == 'e' || input[index] == 'E')) {
            floating = true
            index++
            if (index < input.length && (input[index] == '+' || input[index] == '-')) index++
            if (index >= input.length || input[index] !in '0'..'9') fail()
            while (index < input.length && input[index] in '0'..'9') index++
        }
        val slice = input.substring(start, index)
        if (!floating) slice.toLongOrNull()?.let { return it }
        return slice.toDoubleOrNull()?.takeIf(Double::isFinite) ?: fail()
    }

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    companion object {
        private const val MAX_DEPTH = 40
        private const val MAX_NODES = 150_000
        private const val MAX_CHARS = 5 * 1024 * 1024

        fun parseObject(input: String): Map<String, Any?> {
            if (input.length > MAX_CHARS) {
                throw SubscriptionImportException("JSON 配置格式无效或超过安全解析限制")
            }
            return BoundedJsonReader(input).readRootObject()
        }
    }
}
