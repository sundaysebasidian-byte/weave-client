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
    )

    fun fromLink(raw: String): ExternalImport? {
        val value = raw.trimImportText()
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
                    val query = queryParameters(uri.rawQuery)
                    val source = if (path.isNotEmpty()) decodeUriComponent(path) else query["url"] ?: return null
                    remote(source, query["name"] ?: fragmentName(uri))
                }
            }
            else -> null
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
                LINK_SCHEMES.none { line.startsWith("$it://", ignoreCase = true) }) continue
            val remote = fromLink(line) ?: continue
            if (ClashSubscriptionDocument.hasNodeSectionLine(value)) break
            return remote
        }
        return ExternalImport.Inline(value)
    }

    private fun remote(url: String, name: String?): ExternalImport.Remote? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) != "https") return null
        val host = uri.host?.takeIf(String::isNotBlank) ?: return null
        return ExternalImport.Remote(
            url.trim().substringBefore('#'), host.lowercase(Locale.ROOT), cleanName(name) ?: cleanName(fragmentName(uri)),
        )
    }

    private fun fragmentName(uri: URI): String? = uri.rawFragment?.let(::decodeUriComponent)

    private fun queryParameters(rawQuery: String?): Map<String, String> =
        readSubscriptionQuery(rawQuery, { decode(it).lowercase(Locale.ROOT) }, ::decode)

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)

    private fun decodeUriComponent(value: String): String = decode(value.replace("+", "%2B"))

    private fun cleanName(name: String?): String? = name
        ?.filterNot(Char::isISOControl)
        ?.trim()
        ?.let(LocalSubscriptionNameLimit::truncate)
        ?.takeIf(String::isNotEmpty)
}
