package io.weave.client.routing

import android.content.Context
import androidx.compose.runtime.Immutable
import io.weave.client.lowerHex
import io.weave.client.security.AndroidKeystoreSecretBox
import io.weave.client.security.SecretBox
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

enum class LocalRuleType(val label: String) {
    DOMAIN("完整域名"),
    DOMAIN_SUFFIX("域名后缀"),
    DOMAIN_KEYWORD("域名关键词"),
    IP_CIDR("IPv4 网段"),
    IP_CIDR6("IPv6 网段"),
    DOMAIN_SERVICE("域名服务"),
    EXPRESSION("组合规则"),
}

enum class LocalRuleAction(val label: String) {
    DEFAULT("跟随默认出口"),
    DIRECT("直连"),
    REJECT("阻止"),
}

@Immutable
data class LocalRouteRule(
    val id: String = UUID.randomUUID().toString(),
    val type: LocalRuleType,
    val value: String,
    val action: LocalRuleAction,
    val enabled: Boolean = true,
    val groupId: String? = null,
)

/** Strict, offline validation shared by the editor, matcher and compiler. */
object LocalRouteRuleValidator {
    const val MAX_RULES = 256
    const val MAX_VALUE_LENGTH = 253

    fun normalize(rule: LocalRouteRule): LocalRouteRule {
        val id = rule.id.trim()
        require(UUID_REGEX.matches(id)) { "规则 ID 无效" }
        require(rule.groupId == null || (UUID_REGEX.matches(rule.groupId) && rule.action == LocalRuleAction.REJECT))
        if (rule.type == LocalRuleType.EXPRESSION) require(rule.value.length <= MAX_VALUE_LENGTH &&
            rule.value.all { it in ' '..'~' }) { "组合规则无效或过于复杂" }
        val input = rule.value.trim().lowercase()
        // Older versions accepted signs, leading zeroes and Unicode decimal digits. Keep the
        // same numerical meaning for saved profiles but never pass those spellings to the core.
        val value = if (rule.type == LocalRuleType.IP_CIDR && parseIpv4Cidr(input) == null) {
            canonicalLegacyIpv4(input) ?: input
        } else input
        val domain = rule.type == LocalRuleType.DOMAIN || rule.type == LocalRuleType.DOMAIN_SUFFIX
        val normalized = if (domain) value.removeSuffix(".") else value
        if (rule.type == LocalRuleType.DOMAIN_SERVICE) {
            val service = requireNotNull(DomainService.parse(normalized)) { "域名、端口或网络协议无效" }
            return rule.copy(id = id, value = service.value)
        }
        validate(rule.type, normalized)
        return rule.copy(id = id, value = if (domain) normalized.removePrefix(".") else normalized)
    }

    fun validate(type: LocalRuleType, value: String) {
        require(value.isNotBlank() && value.length <= MAX_VALUE_LENGTH) { "规则值长度无效" }
        require(!value.any { it == '\n' || it == '\r' || it == ',' }) {
            "规则值不能包含换行或逗号"
        }
        when (type) {
            LocalRuleType.EXPRESSION -> require(RouteExpression.parse(value) != null) { "组合规则无效或过于复杂" }
            LocalRuleType.DOMAIN,
            LocalRuleType.DOMAIN_SUFFIX,
            -> require(DOMAIN.matches(value.removePrefix("."))) { "域名无效" }
            LocalRuleType.DOMAIN_SERVICE -> require(DomainService.parse(value) != null) { "域名、端口或网络协议无效" }
            LocalRuleType.DOMAIN_KEYWORD -> require(KEYWORD.matches(value)) { "域名关键词无效" }
            LocalRuleType.IP_CIDR -> require(parseIpv4Cidr(value) != null) { "IPv4 网段无效" }
            LocalRuleType.IP_CIDR6 -> require(parseIpv6Cidr(value) != null) { "IPv6 网段无效" }
        }
    }

    private fun canonicalLegacyIpv4(text: String): String? {
        val parts = text.split('/')
        if (parts.size != 2) return null
        val prefix = parts[1].toIntOrNull()?.takeIf { it in 0..32 } ?: return null
        val octets = parts[0].split('.')
        if (octets.size != 4) return null
        return octets.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
            .joinToString(".", postfix = "/$prefix")
    }

    internal fun parseIpv4Cidr(value: String): Ipv4Cidr? {
        val slash = value.indexOf('/')
        if (slash < 0) return null
        val prefix = decimal(value, slash + 1, value.length, 32) ?: return null
        val address = parseIpv4Address(value, slash) ?: return null
        val mask = if (prefix == 0) 0 else -1 shl (32 - prefix)
        return Ipv4Cidr(address and mask, mask)
    }

    // Accept only portable dotted decimal, without signs, Unicode digits or octal ambiguity.
    internal fun parseIpv4Address(text: String, end: Int): Int? = parseIpv4Address(text, 0, end)

    private fun parseIpv4Address(text: String, startOffset: Int, end: Int): Int? {
        var address = 0
        var start = startOffset
        repeat(4) { index ->
            var next = start
            while (next < end && text[next] != '.') next++
            if ((index == 3) != (next == end)) return null
            val byte = decimal(text, start, next, 255) ?: return null
            address = (address shl 8) or byte
            start = next + 1
        }
        return address
    }

    private fun decimal(text: String, start: Int, end: Int, max: Int): Int? {
        if (start >= end || (end - start > 1 && text[start] == '0')) return null
        var result = 0
        for (index in start until end) {
            val digit = text[index] - '0'
            if (digit !in 0..9) return null
            result = result * 10 + digit
            if (result > max) return null
        }
        return result
    }

    internal fun parseIpv6Cidr(value: String): Ipv6Cidr? {
        val slash = value.indexOf('/')
        if (slash <= 0 || slash == value.lastIndex || value.indexOf('/', slash + 1) >= 0) return null
        val prefix = decimal(value, slash + 1, value.length, 128) ?: return null
        val bytes = parseIpv6AddressRange(value, slash) ?: return null
        val mask = ByteArray(16) { index ->
            val remaining = prefix - index * 8
            when {
                remaining >= 8 -> 0xff.toByte()
                remaining <= 0 -> 0
                else -> (0xff shl (8 - remaining)).toByte()
            }
        }
        for (index in bytes.indices) bytes[index] = (bytes[index].toInt() and mask[index].toInt()).toByte()
        return Ipv6Cidr(bytes, mask)
    }

    /** Pure RFC 4291 numeric IPv6 literal parser; never falls back to system DNS. */
    internal fun parseIpv6Address(
        literal: String,
        @Suppress("UNUSED_PARAMETER") lookup: (String) -> InetAddress = InetAddress::getByName,
    ): ByteArray? = parseIpv6AddressRange(literal, literal.length)

    private fun parseIpv6AddressRange(literal: String, end: Int): ByteArray? {
        if (end < 2 || end > 45 || literal.indexOf(':') !in 0 until end) return null
        val compression = literal.indexOf("::")
        val doubleColon = if (compression >= 0 && compression + 1 < end) compression else -1
        if (doubleColon >= 0) {
            val other = literal.indexOf("::", doubleColon + 2)
            if (other >= 0 && other + 1 < end) return null
        }
        val bytes = ByteArray(16)
        if (doubleColon < 0) {
            val count = parseIpv6Groups(literal, 0, end, bytes, allowIpv4Tail = true)
            return if (count == 8) bytes else null
        }
        val leftCount = if (doubleColon == 0) 0 else
            parseIpv6Groups(literal, 0, doubleColon, bytes, allowIpv4Tail = false)
        if (leftCount < 0 || leftCount >= 8) return null
        val rightStart = doubleColon + 2
        // Store the right groups after the left groups in the same output. Move only
        // the validated suffix to its final position, then zero the compression gap.
        val rightCount = if (rightStart == end) 0 else
            parseIpv6Groups(literal, rightStart, end, bytes, allowIpv4Tail = true, outputGroup = leftCount)
        if (rightCount < 0 || leftCount + rightCount >= 8) return null
        if (rightCount > 0) {
            val from = leftCount * 2
            val to = (8 - rightCount) * 2
            System.arraycopy(bytes, from, bytes, to, rightCount * 2)
            java.util.Arrays.fill(bytes, from, to, 0.toByte())
        }
        return bytes
    }

    private fun parseIpv6Groups(
        text: String,
        start: Int,
        end: Int,
        out: ByteArray,
        allowIpv4Tail: Boolean,
        outputGroup: Int = 0,
    ): Int {
        if (start >= end || text[start] == ':' || text[end - 1] == ':') return -1
        var groups = 0
        var tokenStart = start
        while (tokenStart < end) {
            var tokenEnd = tokenStart
            var hasDot = false
            while (tokenEnd < end && text[tokenEnd] != ':') {
                if (text[tokenEnd] == '.') hasDot = true
                tokenEnd++
            }
            if (tokenEnd == tokenStart) return -1
            if (hasDot) {
                if (!allowIpv4Tail || tokenEnd != end || outputGroup + groups > 6) return -1
                val ipv4 = parseIpv4Address(text, tokenStart, tokenEnd) ?: return -1
                val byteIndex = (outputGroup + groups) * 2
                out[byteIndex] = (ipv4 ushr 24).toByte()
                out[byteIndex + 1] = (ipv4 ushr 16).toByte()
                out[byteIndex + 2] = (ipv4 ushr 8).toByte()
                out[byteIndex + 3] = ipv4.toByte()
                groups += 2
                return groups
            }
            if (outputGroup + groups >= 8 || tokenEnd - tokenStart > 4) return -1
            var value = 0
            for (index in tokenStart until tokenEnd) {
                val digit = hexDigit(text[index])
                if (digit < 0) return -1
                value = (value shl 4) or digit
            }
            val byteIndex = (outputGroup + groups) * 2
            out[byteIndex] = (value ushr 8).toByte()
            out[byteIndex + 1] = (value and 0xff).toByte()
            groups++
            tokenStart = tokenEnd + 1
        }
        return groups
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private val UUID_REGEX = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-5][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}")
    internal fun isDomain(value: String) = DOMAIN.matches(value)
    private val DOMAIN = Regex("(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
    private val KEYWORD = Regex("(?i)[a-z0-9][a-z0-9._-]{0,63}")
}

internal data class Ipv4Cidr(val network: Int, val mask: Int)
internal data class Ipv6Cidr(val network: ByteArray, val mask: ByteArray)

internal fun domainSuffixMatches(host: String, suffix: String): Boolean {
    if (host == suffix) return true
    val boundary = host.length - suffix.length - 1
    return boundary >= 0 && host[boundary] == '.' && host.endsWith(suffix)
}

object LocalRuleMatcher {
    fun firstMatch(host: String, ip: String?, rules: List<LocalRouteRule>, protocol: String? = null, port: Int? = null): LocalRouteRule? {
        val normalizedHost = host.trim().trimEnd('.').lowercase()
        val normalizedIp = ip?.trim().orEmpty()
        var ipv4Checked = false
        var ipv4: Int? = null
        var ipv6Checked = false
        var ipv6: ByteArray? = null
        for (rule in rules) {
            if (!rule.enabled) continue
            val matches = when (rule.type) {
                LocalRuleType.EXPRESSION -> RouteExpression.parse(rule.value)?.matches(normalizedHost, protocol, port) == true
                LocalRuleType.DOMAIN_SERVICE -> DomainService.parse(rule.value)?.matches(normalizedHost, protocol, port) == true
                LocalRuleType.DOMAIN -> normalizedHost == rule.value
                LocalRuleType.DOMAIN_SUFFIX -> domainSuffixMatches(normalizedHost, rule.value)
                LocalRuleType.DOMAIN_KEYWORD -> normalizedHost.contains(rule.value)
                LocalRuleType.IP_CIDR -> {
                    if (!ipv4Checked) {
                        ipv4Checked = true
                        val end = normalizedIp.indexOf('/').let { if (it < 0) normalizedIp.length else it }
                        ipv4 = LocalRouteRuleValidator.parseIpv4Address(normalizedIp, end)
                    }
                    val address = ipv4
                    val cidr = if (address != null) LocalRouteRuleValidator.parseIpv4Cidr(rule.value) else null
                    address != null && cidr != null && address and cidr.mask == cidr.network
                }
                LocalRuleType.IP_CIDR6 -> {
                    if (!ipv6Checked) {
                        ipv6Checked = true
                        ipv6 = LocalRouteRuleValidator.parseIpv6Address(normalizedIp.substringBefore('/'))
                    }
                    ipv6?.let { ipv6Matches(it, rule.value) } == true
                }
            }
            if (matches) return rule
        }
        return null
    }

    private fun ipv6Matches(address: ByteArray, cidr: String): Boolean {
        val parsed = LocalRouteRuleValidator.parseIpv6Cidr(cidr) ?: return false
        return address.indices.all { index ->
            (address[index].toInt() and parsed.mask[index].toInt()) == parsed.network[index].toInt()
        }
    }

}

object LocalRuleCompiler {
    // A rule keeps its id through edits. Counters belong to the exact installed order and contents.
    internal fun revision(rules: List<LocalRouteRule>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val line = StringBuilder()
        var wrote = false
        for (rule in rules) {
            if (!rule.enabled) continue
            if (wrote) digest.update('\n'.code.toByte())
            line.setLength(0)
            line.append(rule.id).append('\u0000').append(rule.type.name).append('\u0000')
                .append(rule.value).append('\u0000').append(rule.action.name).append('\u0000')
                .append(rule.groupId.orEmpty())
            digest.update(line.toString().toByteArray(Charsets.UTF_8))
            wrote = true
        }
        return digest.digest().lowerHex()
    }

    fun compile(rules: List<LocalRouteRule>, usableGroupIds: Set<String> = emptySet()): List<String> = buildList {
        val seen = HashSet<String>()
        for (raw in rules) {
            if (!raw.enabled) continue
            val rule = LocalRouteRuleValidator.normalize(raw)
            if (!seen.add(rule.id)) continue
            val owner = rule.groupId
            val action = if (owner != null && owner in usableGroupIds) CustomProxyGroupValidator.groupName(owner) else when (rule.action) {
                LocalRuleAction.DEFAULT -> "DEFAULT"
                LocalRuleAction.DIRECT -> "DIRECT"
                LocalRuleAction.REJECT -> "REJECT"
            }
            val type = when (rule.type) {
                LocalRuleType.EXPRESSION -> {
                    add(requireNotNull(RouteExpression.parse(rule.value)).rule(action))
                    continue
                }
                LocalRuleType.DOMAIN_SERVICE -> {
                    add(requireNotNull(DomainService.parse(rule.value)).rule(action))
                    continue
                }
                LocalRuleType.DOMAIN -> "DOMAIN"
                LocalRuleType.DOMAIN_SUFFIX -> "DOMAIN-SUFFIX"
                LocalRuleType.DOMAIN_KEYWORD -> "DOMAIN-KEYWORD"
                LocalRuleType.IP_CIDR -> "IP-CIDR"
                LocalRuleType.IP_CIDR6 -> "IP-CIDR6"
            }
            val suffix = if (rule.type == LocalRuleType.IP_CIDR || rule.type == LocalRuleType.IP_CIDR6) {
                ",no-resolve"
            } else {
                ""
            }
            add("$type,${escape(rule.value)},$action$suffix")
        }
    }

    private fun escape(value: String): String = value.replace("\\", "\\\\").replace(",", "\\,")
}

class LocalRouteRuleStore(
    context: Context,
    private val secretBox: SecretBox = AndroidKeystoreSecretBox(),
) {
    private val appContext = context.applicationContext
    private val file = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
    private val associatedData = "weave.local-route-rules.v1".toByteArray(Charsets.UTF_8)

    internal fun snapshot(): List<LocalRouteRule> = io.weave.client.data.ProfileStorage.access(appContext) {
        // A known missing file is a new library; other read failures must propagate.
        if (Files.notExists(file.toPath())) return@access emptyList()
        val array = JSONArray(secretBox.decrypt(file.readText(), associatedData).toString(Charsets.UTF_8))
        require(array.length() <= LocalRouteRuleValidator.MAX_RULES)
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            LocalRouteRuleValidator.normalize(LocalRouteRule(item.getString("id"), LocalRuleType.valueOf(item.getString("type")),
                item.getString("value"), LocalRuleAction.valueOf(item.getString("action")), item.getBoolean("enabled"),
                if (item.has("groupId")) item.getString("groupId") else null))
        }.also { require(it.map { rule -> rule.id }.toSet().size == it.size) }
    }

    fun list(): List<LocalRouteRule> = io.weave.client.data.ProfileStorage.access(appContext) {
        runCatching { snapshot() }.getOrDefault(emptyList())
    }

    internal fun edit(transform: (List<LocalRouteRule>) -> List<LocalRouteRule>): List<LocalRouteRule> =
        io.weave.client.data.ProfileStorage.access(appContext) {
            val current = try {
                snapshot()
            } catch (error: Exception) {
                throw IllegalStateException("规则更新失败", error)
            }
            transform(current).also(::save)
        }

    fun save(rules: List<LocalRouteRule>): Unit = io.weave.client.data.ProfileStorage.access(appContext) {
        require(rules.size <= LocalRouteRuleValidator.MAX_RULES) {
            "最多保存 ${LocalRouteRuleValidator.MAX_RULES} 条本地规则"
        }
        val normalized = rules.map(LocalRouteRuleValidator::normalize)
        require(normalized.map(LocalRouteRule::id).distinct().size == normalized.size) { "规则 ID 重复" }
        val array = JSONArray().apply {
            normalized.forEach { rule ->
                put(
                    JSONObject()
                        .put("id", rule.id)
                        .put("type", rule.type.name)
                        .put("value", rule.value)
                        .put("action", rule.action.name)
                        .put("enabled", rule.enabled).put("groupId", rule.groupId),
                )
            }
        }
        val encrypted = secretBox.encrypt(array.toString().toByteArray(Charsets.UTF_8), associatedData)
        val pending = File(file.parentFile, "${file.name}.pending")
        pending.writeText(encrypted, Charsets.UTF_8)
        runCatching {
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.recoverCatching {
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.getOrElse {
            require(pending.renameTo(file)) { "无法保存本地路由规则" }
        }
    }

    private companion object {
        const val FILE_NAME = "local-route-rules.enc"
    }
}
