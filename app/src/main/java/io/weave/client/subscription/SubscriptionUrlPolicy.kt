package io.weave.client.subscription

import java.net.URI
import java.net.InetAddress

/** RFC 3986 §5.2.2: a query-only reference replaces the query, not the last path segment.
 * URI.resolve can resolve it against the parent directory instead. Preserve raw escaped bytes.
 * Callers must still validate the resolved destination with SubscriptionUrlPolicy.
 */
internal fun URI.resolveSubscriptionReference(reference: String): URI = when {
    reference.startsWith('?') -> URI.create(toString().substringBefore('#').substringBefore('?') + reference)
    reference.isEmpty() -> this
    else -> resolve(reference)
}

/**
 * Provider addresses are often pasted with characters that a URI must escape, such as the `|`
 * between several addresses of a converter. Escape just those and leave everything else alone.
 */
internal fun escapedSubscriptionUrl(raw: String): String {
    val value = raw.trim()
    if (value.none { it in UNESCAPED }) return value
    return buildString { value.forEach { if (it in UNESCAPED) append('%').append(URL_ESCAPE_HEX[it.code ushr 4]).append(URL_ESCAPE_HEX[it.code and 15]) else append(it) } }
}

private const val UNESCAPED = " \"<>\\^`{|}"

private const val URL_ESCAPE_HEX = "0123456789ABCDEF"

private val NUMERIC_COMPONENT = Regex("(?:[0-9]+|0x[0-9a-f]+)")

class SubscriptionUrlPolicy(
    private val allowPrivateNetwork: Boolean = false,
) {
    fun validate(rawUrl: String): URI {
        if (rawUrl.toByteArray(Charsets.UTF_8).size > 8_192) throw SubscriptionImportException("订阅地址过长")
        val uri = runCatching {
            // A label after # is for people. It is never sent, so it is no reason to refuse either.
            URI(escapedSubscriptionUrl(rawUrl).substringBefore('#'))
        }
            .getOrElse { throw SubscriptionImportException("订阅地址格式无效") }

        if (!uri.scheme.equals("https", ignoreCase = true)) {
            throw SubscriptionImportException("订阅地址必须使用 HTTPS")
        }
        if (uri.rawUserInfo != null) {
            throw SubscriptionImportException("请勿把用户名或密码写入订阅地址")
        }
        if (uri.port != -1 && uri.port !in 1..65535) throw SubscriptionImportException("订阅端口无效")

        val host = uri.host?.lowercase()?.trimEnd('.')
            ?: throw SubscriptionImportException("订阅地址缺少有效主机名")
        if (host.any(Char::isWhitespace)) {
            throw SubscriptionImportException("订阅主机名无效")
        }
        if (!allowPrivateNetwork && isLocalOrPrivateLiteral(host)) {
            throw SubscriptionImportException("默认不允许访问本机或私有网络订阅")
        }

        // Do not normalize: that collapses a `//` which belongs to the path of proxied and signed URLs.
        return uri
    }

    /** Returns the same validated address objects that the transport must connect to. */
    fun validateResolvedAddresses(
        uri: URI,
        resolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    ): Array<InetAddress> {
        val host = uri.host ?: throw SubscriptionImportException("订阅地址缺少有效主机名")
        val addresses = try {
            resolver(host)
        } catch (e: java.net.UnknownHostException) {
            throw SubscriptionConnectionFailure("无法解析订阅服务器地址", e)
        } catch (_: Exception) {
            throw SubscriptionImportException("无法解析订阅服务器地址")
        }
        if (addresses.isEmpty()) {
            throw SubscriptionImportException("无法解析订阅服务器地址")
        }
        // Routers may synthesize A records alongside public AAAA answers. Reject the whole
        // answer set on any other non-public address. Keep the original name for TLS and SNI.
        val name = host.lowercase().trimEnd('.')
        val allowFakeIp = uri.scheme.equals("https", ignoreCase = true) &&
            '.' in name && ':' !in name && !isLocalOrPrivateLiteral(name) &&
            name.split('.').any { !NUMERIC_COMPONENT.matches(it) }
        if (addresses.size > 32 || (!allowPrivateNetwork && addresses.any {
                !PublicSubscriptionAddress.isPublic(it) && !(allowFakeIp && PublicSubscriptionAddress.isFakeIp(it))
            })) {
            throw SubscriptionImportException("订阅服务器解析到了本机或私有网络地址")
        }
        return addresses.copyOf()
    }

    private fun isLocalOrPrivateLiteral(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
            return true
        }

        val literal = host.removePrefix("[").removeSuffix("]")
        if (':' !in literal && !literal.all { it in '0'..'9' || it == '.' }) return false
        if ('%' in literal) return true
        return runCatching { !PublicSubscriptionAddress.isPublic(InetAddress.getByName(literal)) }.getOrDefault(true)
    }
}
