package io.weave.client.subscription

import io.weave.client.data.utf8SizeUpTo
import java.net.URI
import java.util.Base64
import java.util.Collections
import java.util.IdentityHashMap
import java.util.regex.Pattern
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.introspector.BeanAccess
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver

/**
 * Materializes explicit subscription providers at import/update time, not at VPN startup.
 * A failed child aborts the transaction; callers keep the previous encrypted subscription.
 * Download callbacks must enforce HTTPS, redirect/address policy and response-size limits.
 */
internal class ClashProviderResolver(
    private val fetch: suspend (String) -> SubscriptionFetchResult,
    private val urlPolicy: SubscriptionUrlPolicy = SubscriptionUrlPolicy(),
) {
    class Expansion(
        val nodes: List<Map<String, Any?>>,
        val rootNodes: Int,
        val providerNodes: Int,
        val collections: Int,
    )

    suspend fun resolve(input: String, source: String): String {
        currentCoroutineContext().ensureActive()
        val document = ClashSubscriptionDocument.unwrap(input)
        val root = ClashSubscriptionDocument.readRootWithKey(document, "proxy-providers") ?: return input
        val expansion = expand(root, document, source) ?: return input
        return ClashYamlCodec.write(mapOf("proxies" to expansion.nodes))
    }

    /** Caller supplies the result of the same bounded decode used to inspect the root nodes. */
    suspend fun expand(root: Map<String, Any?>, document: String, source: String): Expansion? {
        if (!root.containsKey("proxy-providers")) return null
        val providers = root["proxy-providers"] as? Map<*, *>
            ?: throw SubscriptionImportException("订阅节点集合格式无效")
        if (providers.isEmpty()) return null
        requireImport(providers.size <= MAX_PROVIDERS, "订阅引用的节点集合过多")
        val rootRows = ClashYamlCodec.nodes(root)
        requireImport(rootRows.size <= MAX_NODES, "订阅节点数量超过限制")
        // Count every row toward the cap, even when duplicate declarations collapse.
        var remainingNodes = MAX_NODES - rootRows.size
        val output = rootRows.toCollection(LinkedHashSet(rootRows.size * 4 / 3 + 1))
        val uniqueRootCount = output.size
        val downloaded = mutableMapOf<URI, List<Map<String, Any?>>>()
        var remainingBytes = MAX_TOTAL_BYTES - (utf8SizeUpTo(document, MAX_TOTAL_BYTES)
            ?: throw SubscriptionImportException("节点集合总大小超过限制"))

        providers.values.forEach { value ->
            currentCoroutineContext().ensureActive()
            val provider = value as? Map<*, *>
                ?: throw SubscriptionImportException("订阅节点集合格式无效")
            // These need native regexp/override semantics. Do not silently alter the selected
            // node set or copy arbitrary control-plane options into individual proxies.
            requireImport(
                listOf("filter", "exclude-filter", "exclude-type").none {
                    provider[it]?.toString()?.isNotBlank() == true
                },
                "节点集合带有导入过滤条件，请使用不含过滤条件的节点订阅",
            )
            requireImport((provider["header"] as? Map<*, *>)?.isNotEmpty() != true,
                "节点集合需要自定义请求头，请导入完整节点文件")
            val nodes = when (provider["type"]?.toString()?.lowercase()) {
                "http" -> {
                    val url = provider["url"] as? String
                        ?: throw SubscriptionImportException("节点集合缺少 HTTPS 地址")
                    val resolved = runCatching { URI(source).resolveSubscriptionReference(url).toString() }
                        .getOrElse { throw SubscriptionImportException("节点集合地址格式无效") }
                    val uri = urlPolicy.validate(resolved)
                    requireImport(uri.toString() != source, "节点集合不能引用订阅自身")
                    downloaded.getOrPut(uri) {
                        val response = fetch(uri.toString())
                        remainingBytes -= utf8SizeUpTo(response.body, remainingBytes)
                            ?: throw SubscriptionImportException("节点集合总大小超过限制")
                        // Providers may wrap the YAML/JSON node file in Base64, just like main
                        // subscriptions. Resolve that envelope before reading the data map.
                        val child = ClashYamlCodec.read(ClashSubscriptionDocument.unwrap(response.body))
                        requireImport(!child.containsKey("proxy-providers"), "不支持循环或多层节点集合")
                        ClashYamlCodec.nodes(child).also {
                            requireImport(it.isNotEmpty(), "节点集合未返回可用节点，原订阅已保留")
                        }
                    }
                }
                "inline" -> ClashYamlCodec.nodeList(provider["payload"]).also {
                    // A usable root must not hide a missing child and replace the old subscription.
                    requireImport(it.isNotEmpty(), "节点集合未返回可用节点，原订阅已保留")
                }
                else -> throw SubscriptionImportException("仅支持 HTTPS 或内嵌节点集合，请导入完整节点文件")
            }
            requireImport(nodes.size <= remainingNodes, "订阅节点数量超过限制")
            remainingNodes -= nodes.size
            val overrides = when (val value = provider["override"]) {
                null -> emptyMap<Any, Any>()
                is Map<*, *> -> value
                else -> throw SubscriptionImportException("节点集合包含暂不支持的覆盖字段，请导入完整节点文件")
            }
            requireImport(overrides.keys.all { it in ALLOWED_OVERRIDES }, "节点集合包含暂不支持的覆盖字段，请导入完整节点文件")
            val namePrefix = overrides["additional-prefix"]?.toString().orEmpty()
            val nameSuffix = overrides["additional-suffix"]?.toString().orEmpty()
            val flags = NODE_FLAG_OVERRIDES.filter { overrides.containsKey(it) }
            val overridesNodes = namePrefix.isNotEmpty() || nameSuffix.isNotEmpty() || flags.isNotEmpty()
            for (original in nodes) {
                val name = original["name"] ?: throw SubscriptionImportException("节点集合中有节点缺少名称")
                if (!overridesNodes && name is String) {
                    output.add(original)
                } else {
                    val node = original.toMutableMap()
                    node["name"] = namePrefix + name + nameSuffix
                    for (key in flags) node[key] = overrides[key]
                    output.add(node)
                }
            }
        }
        requireImport(output.isNotEmpty(), "订阅中没有可用节点")
        // Same child URL may be used by several identical provider declarations. Deduplicate
        // exact objects only; preserve distinct nodes instead of merging by display name.
        return Expansion(
            output.toList(),
            uniqueRootCount,
            output.size - uniqueRootCount,
            providers.size,
        )
    }

    private fun requireImport(value: Boolean, message: String) {
        if (!value) throw SubscriptionImportException(message)
    }

    private companion object {
        val NODE_FLAG_OVERRIDES = listOf("udp", "skip-cert-verify", "ip-version")
        val ALLOWED_OVERRIDES = NODE_FLAG_OVERRIDES.toSet() + setOf("additional-prefix", "additional-suffix")
        const val MAX_PROVIDERS = 16
        const val MAX_NODES = 10_000
        const val MAX_TOTAL_BYTES = 5 * 1024 * 1024
    }
}

/** Data-only YAML with bounded aliases/depth/expansion and no reflective deserialization. */
internal object ClashYamlCodec {
    private val STRICT_BOOL_PATTERN: Pattern = Pattern.compile("^(?:true|True|TRUE|false|False|FALSE)$")

    private fun yaml(onAnchor: (() -> Unit)? = null): Yaml {
        val loader = LoaderOptions().apply {
            isAllowDuplicateKeys = false
            // A large legitimate subscription can merge the same defaults into hundreds of
            // nodes. Expanded value/depth limits below still reject alias bombs and cycles.
            maxAliasesForCollections = 1000
            nestingDepthLimit = 40
            codePointLimit = 5 * 1024 * 1024
        }
        val dumper = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isAllowUnicode = true
            if (onAnchor != null) {
                val standard = anchorGenerator
                anchorGenerator = org.yaml.snakeyaml.serializer.AnchorGenerator { node ->
                    onAnchor()
                    standard.nextAnchor(node)
                }
            }
        }
        val resolver = object : Resolver() {
            override fun addImplicitResolvers() {
                // Mihomo treats plain yes/no/on/off as strings, not YAML 1.1 booleans.
                addImplicitResolver(Tag.BOOL, STRICT_BOOL_PATTERN, "tTfF")
                addImplicitResolver(Tag.INT, INT, "-+0123456789")
                addImplicitResolver(Tag.FLOAT, FLOAT, "-+0123456789.")
                addImplicitResolver(Tag.MERGE, MERGE, "<")
                addImplicitResolver(Tag.NULL, NULL, "~nN\u0000")
                addImplicitResolver(Tag.NULL, EMPTY, null)
            }
        }
        // Subscription converters protect all-digit secrets as `!<str> 123456`.
        val constructor = object : SafeConstructor(loader) {
            init { yamlConstructors[Tag("str")] = ConstructYamlStr() }
        }
        return Yaml(constructor, Representer(dumper), dumper, loader, resolver).apply {
            // Android has no java.beans package. This codec handles maps/lists/scalars only;
            // force the Android-compatible accessor path even in an obfuscated build.
            setBeanAccess(BeanAccess.FIELD)
        }
    }

    fun read(document: String): Map<String, Any?> = CanonicalClashYaml.read(document) ?: readGeneral(document)

    internal fun readGeneral(document: String): Map<String, Any?> {
        try {
            val raw = yaml().load<Any?>(document)
            val visiting = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
            var remaining = 150_000
            fun copy(value: Any?, depth: Int): Any? {
                check(depth <= 40 && --remaining >= 0)
                return when (value) {
                    null, is String, is Number, is Boolean -> value
                    is Map<*, *> -> {
                        check(visiting.add(value))
                        val result = LinkedHashMap<String, Any?>(value.size + value.size / 3 + 1)
                        for ((key, child) in value) {
                            check(key is String)
                            result[key] = copy(child, depth + 1)
                        }
                        visiting.remove(value)
                        result
                    }
                    is List<*> -> {
                        check(visiting.add(value))
                        val result = value.map { copy(it, depth + 1) }
                        visiting.remove(value)
                        result
                    }
                    else -> error("Unsupported YAML value")
                }
            }
            @Suppress("UNCHECKED_CAST")
            return copy(raw, 0) as? Map<String, Any?> ?: error("Mapping required")
        } catch (_: Exception) {
            // Parser exceptions can quote whole lines, including passwords and subscription URLs.
            throw SubscriptionImportException("Clash YAML 格式无效或超过安全解析限制")
        }
    }

    fun nodes(root: Map<String, Any?>): List<Map<String, Any?>> {
        val value = root["proxies"]
        val list = value as? List<*> ?: return nodeList(value)
        val tail = list.indexOfFirst { it !is Map<*, *> }
        // read() already detached this list; scanning it proved every element is a map.
        // The legacy sublist below must still be copied so the discarded rule tail can be freed.
        @Suppress("UNCHECKED_CAST")
        if (tail < 0) return list as List<Map<String, Any?>>
        if (tail == 0) return nodeList(value)
        // Pre-alpha70's line-based sanitizer removed an unindented `rules:` heading but
        // retained its `- DOMAIN,...` lines. YAML then attached thousands of rule strings to
        // the preceding proxies sequence. Old metadata skipped them; strict startup rejected
        // the whole subscription, including unrelated app routes/default exits.
        // Recover only that precise shape: complete node maps followed exclusively by known
        // rule strings. Never execute the tail, drop arbitrary malformed nodes, or modify the
        // encrypted source. Current normalization writes only these actual proxy objects.
        val nodes = list.subList(0, tail)
        if (nodes.all { item ->
                val node = item as Map<*, *>
                return@all !node["name"]?.toString().isNullOrBlank() && !node["type"]?.toString().isNullOrBlank()
            } && list.subList(tail, list.size).all(::isLegacyRuleLine)
        ) return nodeList(nodes)
        return nodeList(value)
    }

    private fun isLegacyRuleLine(value: Any?): Boolean {
        if (value !is String) return false
        val delimiter = value.indexOf(',')
        if (delimiter < 0) return false
        val type = value.substring(0, delimiter)
        if (type !in LEGACY_RULE_TYPES) return false
        val minimum = if (type == "MATCH" || type == "FINAL") 2 else 3
        var fields = 1
        var nonblank = false
        for (index in delimiter + 1 until value.length) {
            when (val char = value[index]) {
                '\n', '\r' -> return false
                ',' -> {
                    if (!nonblank) return false
                    fields++
                    nonblank = false
                }
                else -> if (!char.isWhitespace()) nonblank = true
            }
        }
        return nonblank && fields + 1 >= minimum
    }

    private val LEGACY_RULE_TYPES = setOf(
        "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-REGEX", "GEOSITE", "GEOIP",
        "IP-CIDR", "IP-CIDR6", "IP-SUFFIX", "IP-ASN", "SRC-IP-CIDR", "SRC-IP-SUFFIX",
        "SRC-GEOIP", "SRC-IP-ASN", "DST-PORT", "SRC-PORT", "IN-PORT", "IN-TYPE", "IN-USER",
        "PROCESS-NAME", "PROCESS-PATH", "PROCESS-NAME-REGEX", "PROCESS-PATH-REGEX",
        "RULE-SET", "NETWORK", "UID", "MATCH", "FINAL",
    )

    fun nodeList(value: Any?): List<Map<String, Any?>> {
        if (value == null) return emptyList()
        val list = value as? List<*> ?: throw SubscriptionImportException("节点列表格式无效")
        @Suppress("UNCHECKED_CAST")
        return list.map { it as? Map<String, Any?> ?: throw SubscriptionImportException("节点字段格式无效") }
    }

    /** [onAnchor] fires only from the general writer, which is the one that can emit anchors. */
    fun write(value: Map<String, Any?>, onAnchor: (() -> Unit)? = null): String =
        CanonicalClashYaml.write(value) ?: writeGeneral(value, onAnchor)

    internal fun writeGeneral(value: Map<String, Any?>, onAnchor: (() -> Unit)? = null): String = yaml(onAnchor).dump(value)
}
