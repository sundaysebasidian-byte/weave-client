package io.weave.client.subscription.convert

import io.weave.client.subscription.SubscriptionImportException

/** The profile signs in with a user name that it does not contain. */
internal class OpenVpnCredentialsNeeded : SubscriptionImportException("这份 OpenVPN 配置需要用户名和密码")

/** Never printed: a data class would put the password into its text. */
internal class OpenVpnAccount(val user: String, val password: String) {
    val valid: Boolean get() = user.isNotBlank() && (user + password).none(Char::isISOControl)
}

/**
 * An OpenVPN client profile (`.ovpn`) with its certificates inside.
 *
 * The core supports a subset of OpenVPN. Everything that would change how the connection is made
 * and that the core lacks is refused, because ignoring it only fails later without a reason.
 */
internal object OpenVpnReader {
    private val BLOCK = Regex("<([a-z0-9-]+)>")
    private val REMOTE = Regex("(?m)^\\s*remote\\s+\\S")
    private val MARKER = Regex("(?m)^\\s*(?:client|tls-client|dev(?:-type)?\\s+(?:tun|tap)\\S*|<ca>)\\s*(?:[#;].*)?$")
    private val CIPHERS = setOf(
        "AES-128-GCM", "AES-192-GCM", "AES-256-GCM", "AES-128-CBC", "AES-192-CBC", "AES-256-CBC", "CHACHA20-POLY1305",
    )
    /** What an OpenVPN client offers when its profile names no ciphers. */
    private val DEFAULT_CIPHERS = listOf("AES-256-GCM", "AES-128-GCM", "CHACHA20-POLY1305")
    private val DIGESTS = setOf("MD5", "SHA1", "SHA256", "SHA384", "SHA512")
    private val FILE_KEYS = setOf("ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "pkcs12")
    /** Obfuscation patches, outer proxies and static keys that the core cannot reproduce. */
    private val UNSUPPORTED = setOf("scramble", "http-proxy", "socks-proxy", "secret", "pkcs11-id", "fragment")
    private const val CREDENTIALS = "auth-user-pass"
    /** Followed by the option as the profile spells it. */
    const val UNSUPPORTED_OPTION = "随包内核不支持这份 OpenVPN 配置里的选项"

    private class Remote(val host: String, val portText: String?, val proto: String?) {
        val portIdentity: Any? get() = portText?.toIntOrNull() ?: portText
    }

    fun matches(text: String): Boolean = REMOTE.containsMatchIn(text) && MARKER.containsMatchIn(text)

    /** Puts the typed account into the profile, in the form that OpenVPN itself defines for it. */
    fun withAccount(text: String, account: OpenVpnAccount?): String {
        if (account == null || !matches(text)) return text
        require(account.valid)
        return text.trimEnd() + "\n<$CREDENTIALS>\n${account.user}\n${account.password}\n</$CREDENTIALS>\n"
    }

    fun read(text: String): ConvertedNodes {
        val options = LinkedHashMap<String, List<String>>()
        val blocks = HashMap<String, String>()
        val remotes = ArrayList<Remote>()
        var label: String? = null
        var defaultRemotePort: String? = null
        val lines = text.lineSequence().iterator()
        while (lines.hasNext()) {
            val line = lines.next().trim()
            if (line.startsWith('#') || line.startsWith(';')) {
                if (label == null) label = line.substringAfter("FRIENDLY_NAME=", "").trim().ifEmpty { null }
                continue
            }
            val block = BLOCK.matchEntire(line)?.groupValues?.get(1)
            // A <connection> block only groups the options of one server.
            if (block != null && block != "connection") {
                val content = StringBuilder()
                var closed = false
                while (lines.hasNext()) {
                    val inner = lines.next()
                    if (inner.trim() == "</$block>") {
                        closed = true
                        break
                    }
                    content.append(inner.trimEnd()).append('\n')
                }
                if (!closed) throw NodeRejected(SkipReason.MALFORMED, "OpenVPN 内嵌配置缺少结束标签")
                blocks[block] = content.toString().trim('\n')
                continue
            }
            val words = words(line)
            val key = words.firstOrNull()?.removePrefix("--")?.lowercase() ?: continue
            val values = words.drop(1)
            if (key == "remote") {
                values.firstOrNull()?.let { remotes += Remote(it, values.getOrNull(1), values.getOrNull(2)) }
            } else {
                options[key] = values
                // Both directives update the default remote port. Keep the last spelling
                // and distinguish invalid explicit values from an omitted port.
                if (key == "port" || key == "rport") defaultRemotePort = values.firstOrNull().orEmpty()
            }
        }

        val collector = NodeCollector()
        val name = label?.takeIf { it.length <= 60 } ?: "OpenVPN"
        val distinct = remotes.distinctBy { Triple(it.host, it.portIdentity, it.proto) }
        distinct.forEachIndexed { index, remote ->
            val title = if (distinct.size == 1) name else "$name ${index + 1}"
            collector.collect(title) { listOf(node(title, remote, defaultRemotePort, options, blocks)) }
        }
        return collector.finish("未识别到受支持的节点或配置")
    }

    private fun node(name: String, remote: Remote, defaultRemotePort: String?, options: Map<String, List<String>>, blocks: Map<String, String>) =
        ProxyNode(name, CoreProtocol.OPENVPN).apply {
            fun first(key: String) = options[key]?.firstOrNull()
            fun unsupported(what: String): Nothing = reject(SkipReason.OPTION, "$UNSUPPORTED_OPTION · $what")

            UNSUPPORTED.firstOrNull { it in options || it in blocks }?.let(::unsupported)
            val device = first("dev-type") ?: first("dev")
            if (device?.startsWith("tap") == true) unsupported("dev tap")
            val selectedPort = remote.portText ?: defaultRemotePort
            endpoint(remote.host, if (selectedPort == null) 1194 else selectedPort.toIntOrNull())
            val proto = (remote.proto ?: first("proto") ?: "udp").lowercase()
            this["proto"] = when {
                proto.startsWith("udp") -> "udp"
                proto.startsWith("tcp") -> "tcp"
                else -> unsupported("proto $proto")
            }

            val missing = FILE_KEYS.firstOrNull { key ->
                key !in blocks && options[key]?.firstOrNull()?.let { it != "[inline]" } == true
            }
            if (missing != null) reject(SkipReason.INCOMPLETE, "OpenVPN 配置引用了外部文件，请导入证书已内嵌的配置")
            if ("pkcs12" in blocks) unsupported("pkcs12")
            require("ca", pem(blocks["ca"]), "OpenVPN 配置缺少 CA 证书")
            this["cert"] = pem(blocks["cert"])
            this["key"] = pem(blocks["key"])
            for (key in listOf("tls-auth", "tls-crypt", "tls-crypt-v2")) this[key] = blocks[key]
            if ("tls-auth" in blocks) this["key-direction"] = first("key-direction") ?: options["tls-auth"]?.getOrNull(1)

            if (CREDENTIALS in options || CREDENTIALS in blocks) {
                val account = blocks[CREDENTIALS]?.lines().orEmpty()
                val user = account.firstOrNull()?.trim().orEmpty()
                if (user.isEmpty()) throw OpenVpnCredentialsNeeded()
                this["username"] = user
                this["password"] = account.getOrNull(1)
            } else if (get("cert") == null || get("key") == null) {
                reject(SkipReason.INCOMPLETE, "OpenVPN 配置缺少客户端证书")
            }

            val cipher = first("cipher")?.uppercase()
            val listed = (first("data-ciphers") ?: first("ncp-ciphers"))?.split(':')
                ?.flatMap { if (it.equals("DEFAULT", true)) DEFAULT_CIPHERS else listOf(it.removePrefix("?").uppercase()) }
            // Modern clients offer the default list even when the profile still names an old cipher.
            val offered = (listed ?: (DEFAULT_CIPHERS + listOfNotNull(cipher))).filter(CIPHERS::contains).distinct()
            if (offered.isEmpty()) unsupported("cipher ${cipher ?: listed?.joinToString(":")}")
            this["data-ciphers"] = offered
            this["cipher"] = cipher?.takeIf(CIPHERS::contains) ?: offered.first()
            this["data-ciphers-fallback"] = first("data-ciphers-fallback")?.uppercase()?.takeIf(CIPHERS::contains)
            // OpenVPN's default differs from the core's.
            val digest = (first("auth") ?: "SHA1").uppercase().replace("SHA-", "SHA")
            if (digest !in DIGESTS) unsupported("auth $digest")
            this["auth"] = digest
            val compression = first("compress")?.lowercase()
            if ("compress" in options && compression != "lzo" && compression != "migrate") unsupported("compress ${compression.orEmpty()}".trim())
            // The core's "yes" only adds the framing that every comp-lzo server expects.
            if ("comp-lzo" in options || compression == "lzo") this["comp-lzo"] = "yes"

            val keepAlive = options["keepalive"].orEmpty()
            this["ping"] = (first("ping") ?: keepAlive.getOrNull(0))?.toIntOrNull()?.takeIf { it > 0 }
            this["ping-restart"] = (first("ping-restart") ?: keepAlive.getOrNull(1))?.toIntOrNull()?.takeIf { it > 0 }
            this["mtu"] = first("tun-mtu")?.toIntOrNull()?.takeIf { it in 576..9000 }
        }

    /** Certificates usually follow a readable dump that the core does not need. */
    private fun pem(block: String?): String? = block?.let { text ->
        val start = text.indexOf("-----BEGIN ")
        if (start < 0) text else text.substring(start)
    }

    /** Splits one directive, honoring quotes and comments as OpenVPN does. */
    private fun words(line: String): List<String> {
        val result = ArrayList<String>()
        val word = StringBuilder()
        var quote: Char? = null
        var open = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == '\\' && quote != '\'' && index + 1 < line.length -> { word.append(line[++index]); open = true }
                quote != null -> if (char == quote) quote = null else word.append(char)
                char == '"' || char == '\'' -> { quote = char; open = true }
                char.isWhitespace() -> if (open) { result += word.toString(); word.clear(); open = false }
                (char == '#' || char == ';') && !open -> return result
                else -> { word.append(char); open = true }
            }
            index++
        }
        if (open) result += word.toString()
        return result
    }
}
