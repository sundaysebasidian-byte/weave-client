package io.weave.client.subscription

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * A subscription offered by another app (browser deep link, share sheet, file manager).
 * Nothing is fetched or stored until the user confirms it in the UI.
 */
sealed interface ExternalImport {
    /** A remote subscription; [url] is always HTTPS. */
    data class Remote(val url: String, val host: String, val suggestedName: String?) : ExternalImport {
        override fun toString() = "ExternalImport.Remote"
    }

    /** Inline content (node URIs, Base64, YAML/JSON text) shared as text. */
    data class Inline(val text: String) : ExternalImport {
        override fun toString() = "ExternalImport.Inline"
    }

    /** A content:// document; read only after confirmation. */
    data class Document(val uri: String, val displayName: String?) : ExternalImport {
        override fun toString() = "ExternalImport.Document"
    }
}

/** Strip only a leading UTF-8 signature, never U+FEFF inside a label or provider query. */
internal fun String.trimImportText(): String = trim().removePrefix("\uFEFF").trimStart()

object ExternalImportParser {
    private const val MAX_TEXT_LENGTH = 5 * 1024 * 1024

    /** Client URL schemes whose `install-config`/`import` links carry a subscription URL. */
    val LINK_SCHEMES = setOf(
        "clash", "clashmeta", "clash-verge", "clashmi", "flclash", "karing", "sing-box", "hiddify", "weave",
        "mihomo",
    )

    /**
     * Schemes that belong to other installed apps. Weave does not register for them, but accepts
     * such a link when the user pastes or scans it here.
     */
    private val FOREIGN_SCHEMES = setOf("sub", "v2rayng", "v2raytun", "shadowrocket", "stash", "surge", "happ", "sn")
    internal val PASTED_SCHEMES = LINK_SCHEMES + FOREIGN_SCHEMES
    private val PASTED_LINK_PREFIXES = PASTED_SCHEMES.map { "$it://" }

    fun fromLink(raw: String): ExternalImport? = parseLink(raw, 0)

    private fun parseLink(raw: String, depth: Int): ExternalImport? {
        if (depth > 4) return null
        val value = escapedSubscriptionUrl(raw.trimImportText())
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        return when (val scheme = uri.scheme?.lowercase(Locale.ROOT)) {
            "https" -> remote(value, null)
            in LINK_SCHEMES -> {
                if (scheme == "weave" && uri.host.equals("lan", true)) return null
                // In a literal path wrapper, the query belongs to the provider, even if it
                // contains keys named "url" or "name". Encoded paths may have outer metadata.
                val path = if ((scheme == "hiddify" || scheme == "weave") && uri.host.equals("import", true))
                    uri.rawPath?.removePrefix("/").orEmpty() else ""
                if (path.startsWith("https://", ignoreCase = true)) {
                    val source = if (uri.rawQuery == null) path else "$path?${uri.rawQuery}"
                    remote(source, fragmentName(uri))
                } else {
                    unescapedUrl(uri)?.let { (source, name) -> return remote(source, name) }
                    val query = queryParameters(uri.rawQuery)
                    val source = if (path.isNotEmpty()) decodeUriComponent(path) else query["url"] ?: return null
                    remote(source, query["name"] ?: fragmentName(uri))
                }
            }
            in FOREIGN_SCHEMES -> foreignLink(value.substringAfter("://"), uri, depth)
            else -> null
        }
    }

    /** `add/https://…`, `sub://<Base64 address>` or the usual `?url=`. */
    private fun foreignLink(body: String, uri: URI, depth: Int): ExternalImport? {
        val inner = WRAPPED_LINK.find(body)?.value
        if (inner != null) return parseLink(inner, depth + 1)
        unescapedUrl(uri)?.let { (source, name) -> return remote(source, name) }
        val query = queryParameters(uri.rawQuery)
        val encoded = if (uri.scheme.equals("sub", true)) body.substringBefore('#').substringBefore('?') else null
        val source = query["url"] ?: runCatching { decodeSubscriptionEnvelope(encoded.orEmpty()).trim() }.getOrNull() ?: return null
        return remote(source, query["name"] ?: query["remarks"] ?: query["remark"] ?: fragmentName(uri))
    }

    /**
     * Many sites forget to encode the address, so its own parameters look like the link's. Only an
     * address with a query of its own is ambiguous; a name after it still belongs to the link.
     */
    private fun unescapedUrl(uri: URI): Pair<String, String?>? {
        val source = UNESCAPED_URL.find(uri.rawQuery ?: return null)?.groupValues?.get(1) ?: return null
        val name = source.substringAfterLast("&name=", "").takeIf { it.isNotEmpty() && '&' !in it }
        return if (name == null) source to fragmentName(uri) else source.removeSuffix("&name=$name") to decode(name)
    }

    private val WRAPPED_LINK = Regex("(?<=^|/)(?:https|sub)://.+$", RegexOption.IGNORE_CASE)
    private val UNESCAPED_URL = Regex("(?:^|&)url=(https://[^?]+\\?.+)$", RegexOption.IGNORE_CASE)

    const val MAX_SELECTION = 64 * 1024

    /** A selection has no share-sheet caption. Accept only a whole link or a parseable node document. */
    internal fun fromSelection(text: String): ExternalImport? {
        if (text.length !in 1..MAX_SELECTION || '\u0000' in text) return null
        val value = text.trimImportText()
        if (value.isEmpty()) return null
        return try {
            val remote = fromLink(value) as? ExternalImport.Remote
            if (remote != null) {
                SubscriptionUrlPolicy().validate(remote.url)
                remote
            } else {
                ExternalImport.Inline(value).takeIf { SubscriptionPayloadParser().parse(value).nodeCount > 0 }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Shared plain text: a link if it is one, otherwise inline subscription content. */
    fun fromSharedText(text: String): ExternalImport? {
        val value = text.trimImportText()
        if (value.isEmpty() || value.length > MAX_TEXT_LENGTH) return null
        if (!value.contains('\n')) fromLink(value)?.let { return it }
        // Share sheets often prepend a title. Keep a complete provider document together,
        // even when its other URL lines start at column zero.
        for (raw in value.lineSequence()) {
            val line = raw.trimImportText()
            if (!line.startsWith("https://", ignoreCase = true) &&
                PASTED_LINK_PREFIXES.none { line.startsWith(it, ignoreCase = true) }) continue
            val remote = fromLink(line) ?: continue
            if (ClashSubscriptionDocument.hasNodeSectionLine(value)) break
            return remote
        }
        return ExternalImport.Inline(value)
    }

    private fun remote(url: String, name: String?): ExternalImport.Remote? {
        val address = escapedSubscriptionUrl(url)
        val uri = runCatching { URI(address) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) != "https") return null
        val host = uri.host?.takeIf(String::isNotBlank) ?: return null
        return ExternalImport.Remote(
            address.substringBefore('#'), host.lowercase(Locale.ROOT), cleanName(name) ?: cleanName(fragmentName(uri)),
        )
    }

    private fun fragmentName(uri: URI): String? = uri.rawFragment?.let(::decodeUriComponent)

    private fun queryParameters(rawQuery: String?): Map<String, String> =
        readSubscriptionQuery(rawQuery, { decode(it).lowercase(Locale.ROOT) }, ::decode)

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)

    private fun decodeUriComponent(value: String): String = decode(value.replace("+", "%2B"))

    private fun cleanName(name: String?): String? = name
        ?.filterNot { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
        ?.trim()
        ?.let(LocalSubscriptionNameLimit::truncate)
        ?.takeIf(String::isNotEmpty)
}
