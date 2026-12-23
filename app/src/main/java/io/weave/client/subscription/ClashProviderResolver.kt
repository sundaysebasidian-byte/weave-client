package io.weave.client.subscription

import io.weave.client.data.utf8SizeUpTo
import io.weave.client.subscription.convert.ClashNodes
import io.weave.client.subscription.convert.ConvertedNodes
import io.weave.client.subscription.convert.NodeDocuments
import io.weave.client.subscription.convert.ProviderRules
import io.weave.client.subscription.convert.SkipReason
import io.weave.client.subscription.convert.SkippedNode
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
    /** Collections may ask for their own request headers, which only their own host may see. */
    private val fetchWithHeaders: suspend (String, Map<String, List<String>>) -> SubscriptionFetchResult = { url, _ -> fetch(url) },
) {
    class Expansion(
        val nodes: List<Map<String, Any?>>,
        val rootNodes: Int,
        val providerNodes: Int,
        val collections: Int,
        val skipped: List<SkippedNode>,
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
        val rootNodes = ClashNodes.usable(ClashYamlCodec.nodeEntries(root), mayBeEmpty = true)
        val rootRows = rootNodes.nodes
        val skipped = rootNodes.skipped.toMutableList()
        requireImport(rootRows.size <= MAX_NODES, "订阅节点数量超过限制")
        // Count every row toward the cap, even when duplicate declarations collapse.
        var remainingNodes = MAX_NODES - rootRows.size
        val output = rootRows.toCollection(LinkedHashSet(rootRows.size * 4 / 3 + 1))
        val uniqueRootCount = output.size
        val downloaded = mutableMapOf<Pair<URI, Map<String, List<String>>>, ConvertedNodes>()
        var remainingBytes = MAX_TOTAL_BYTES - (utf8SizeUpTo(document, MAX_TOTAL_BYTES)
            ?: throw SubscriptionImportException("节点集合总大小超过限制"))
        var unusable: SubscriptionImportException? = null

        providers.forEach { (key, value) ->
            currentCoroutineContext().ensureActive()
            val provider = value as? Map<*, *>
                ?: throw SubscriptionImportException("订阅节点集合格式无效")
            val rules = try {
                ProviderRules.read(provider)
            } catch (unsupported: SubscriptionImportException) {
                // Retrying cannot help, unlike a failed download, so the rest is still imported.
                unusable = unsupported
                skipped += SkippedNode(key?.toString(), SkipReason.OPTION)
                return@forEach
            }
            val converted = when (provider["type"]?.toString()?.lowercase()) {
                "http" -> {
                    val url = provider["url"] as? String
                        ?: throw SubscriptionImportException("节点集合缺少 HTTPS 地址")
                    val resolved = runCatching { URI(source).resolveSubscriptionReference(url).toString() }
                        .getOrElse { throw SubscriptionImportException("节点集合地址格式无效") }
                    val uri = urlPolicy.validate(resolved)
                    requireImport(uri.toString() != source, "节点集合不能引用订阅自身")
                    downloaded.getOrPut(uri to rules.headers) {
                        val response = if (rules.headers.isEmpty()) fetch(uri.toString())
                            else fetchWithHeaders(uri.toString(), rules.headers)
                        remainingBytes -= utf8SizeUpTo(response.body, remainingBytes)
                            ?: throw SubscriptionImportException("节点集合总大小超过限制")
                        readChild(response.body)
                    }
                }
                "inline" -> {
                    val payload = provider["payload"] ?: emptyList<Any>()
                    ClashNodes.usable(payload as? List<*> ?: throw SubscriptionImportException("节点列表格式无效"))
                }
                else -> {
                    unusable = SubscriptionImportException("仅支持 HTTPS 或内嵌节点集合，请导入完整节点文件")
                    skipped += SkippedNode(key?.toString(), SkipReason.OPTION)
                    return@forEach
                }
            }
            // A usable root must not hide a missing child and replace the old subscription.
            requireImport(converted.nodes.isNotEmpty(), "节点集合未返回可用节点，原订阅已保留")
            requireImport(converted.nodes.size <= remainingNodes, "订阅节点数量超过限制")
            remainingNodes -= converted.nodes.size
            skipped += converted.skipped
            output += rules.apply(converted.nodes)
        }
        if (output.isEmpty()) throw unusable ?: SubscriptionImportException("订阅中没有可用节点")
        // Same child URL may be used by several identical provider declarations. Deduplicate
        // exact objects only; preserve distinct nodes instead of merging by display name.
        return Expansion(
            output.toList(),
            uniqueRootCount,
            output.size - uniqueRootCount,
            providers.size,
            skipped,
        )
    }

    /** A collection may be written in any format that a subscription may. */
    private fun readChild(body: String): ConvertedNodes {
        val root = ClashSubscriptionDocument.readRoot(ClashSubscriptionDocument.unwrap(body))
        requireImport(root?.containsKey("proxy-providers") != true, "不支持循环或多层节点集合")
        return if (root?.containsKey("proxies") == true) ClashNodes.read(root) else NodeDocuments.read(body).second
    }

    private fun requireImport(value: Boolean, message: String) {
        if (!value) throw SubscriptionImportException(message)
    }

    private companion object {
        const val MAX_PROVIDERS = 16
        const val MAX_NODES = 10_000
        const val MAX_TOTAL_BYTES = 5 * 1024 * 1024
    }
}

/** Data-only YAML with bounded aliases/depth/expansion and no reflective deserialization. */
internal object ClashYamlCodec {
    private val STRICT_BOOL_PATTERN: Pattern = Pattern.compile("^(?:true|True|TRUE|false|False|FALSE)$")

    /**
     * Plain text that is a string here but an octal number or a date to the core's YAML library.
     * Written without quotes, a password of this form would arrive as something else.
     */
    internal val TYPED_IN_CORE: Pattern = Pattern.compile("[-+]?0[oO][0-7_]+|[0-9]{4}-[0-9].*")

    private fun yaml(onAnchor: (() -> Unit)? = null, writing: Boolean = false): Yaml {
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
        if (writing) resolver.addImplicitResolver(Tag.TIMESTAMP, TYPED_IN_CORE, "-+0123456789")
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

    /** Every member of `proxies`, usable or not; see [ClashNodes][io.weave.client.subscription.convert.ClashNodes]. */
    fun nodeEntries(root: Map<String, Any?>): List<Any?> {
        val value = root["proxies"] ?: return emptyList()
        val list = value as? List<*> ?: throw SubscriptionImportException("节点列表格式无效")
        // Pre-alpha70's line-based sanitizer removed an unindented `rules:` heading but
        // retained its `- DOMAIN,...` lines. YAML then attached thousands of rule strings to
        // the preceding proxies sequence. They were never nodes, so they are not reported as
        // skipped ones either. Current normalization writes only actual proxy objects.
        // Copy the rest so the discarded tail can be freed.
        return if (list.any(::isLegacyRuleLine)) list.filterNot(::isLegacyRuleLine) else list
    }

    fun nodes(root: Map<String, Any?>): List<Map<String, Any?>> = nodeList(nodeEntries(root))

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

    internal fun writeGeneral(value: Map<String, Any?>, onAnchor: (() -> Unit)? = null): String = yaml(onAnchor, writing = true).dump(value)
}
