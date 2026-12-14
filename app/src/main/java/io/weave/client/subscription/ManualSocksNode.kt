package io.weave.client.subscription

internal const val MANUAL_SOCKS_SOURCE = "local://weave-manual-socks5-v1"

/** Version 1 intentionally supports TCP SOCKS5, not arbitrary proxy dictionaries. */
internal class ManualSocksNode(
    override val name: String,
    override val host: String,
    override val port: String,
    override val user: String,
    override val password: String,
) : ManualNodeDraft {
    override val protocol = ManualProtocol.SOCKS
    override fun materialize(previous: Map<String, Any?>): Map<String, Any?> {
        require(name.isNotBlank() && name.length <= 64 && validText(name))
        val labels = host.split('.')
        require(host.length in 1..253 && labels.all { HOST_LABEL.matches(it) })
        // Numeric hosts must be canonical dotted IPv4, not legacy decimal/octal variants.
        if (labels.all { part -> part.all { it in '0'..'9' } }) require(labels.size == 4 &&
            labels.all { part -> part.toIntOrNull()?.let { n -> n in 0..255 && n.toString() == part } == true })
        val number = port.toIntOrNull()
        require(number != null && number in 1..65535 && number.toString() == port)
        require(password.isEmpty() == user.isEmpty())
        require(listOf(password, user).all {
            it.toByteArray(Charsets.UTF_8).size <= 255 && validText(it)
        })
        require(previous.isEmpty() || read(previous) != null && name == previous["name"])
        return LinkedHashMap(previous).apply {
            put("type", "socks5")
            put("name", name)
            put("server", host)
            put("port", number)
            if (previous.isEmpty()) put("udp", false)
            if (user.isEmpty()) {
                remove("username")
                remove("password")
            } else {
                put("username", user)
                put("password", password)
            }
        }
    }

    companion object {
        private val EDITABLE_OR_PRESERVED = setOf("name", "type", "server", "port", "udp", "username", "password",
            "interface-name", "ip-version")
        private val HOST_LABEL = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
        private fun validText(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val point = text.codePointAt(i)
                if (Character.isISOControl(point) || Character.getType(point) == Character.FORMAT.toInt() ||
                    point in 0xD800..0xDFFF) return false
                i += Character.charCount(point)
            }
            return true
        }

        /** An editor must never silently drop another top-level field or malformed trailing entry. */
        fun singleEntry(root: Map<String, Any?>): Map<String, Any?> {
            require(root.keys == setOf("proxies") && (root["proxies"] as? List<*>)?.size == 1)
            return ClashYamlCodec.nodes(root).single()
        }

        fun read(node: Map<String, Any?>): ManualSocksNode? {
            if (node["type"] != "socks5" || node["udp"] != false || node.keys.any { it !in EDITABLE_OR_PRESERVED }) return null
            if (listOf("interface-name", "ip-version").any { node.containsKey(it) && node[it] !is String }) return null
            val host = node["server"] as? String ?: return null
            val name = node["name"] as? String ?: return null
            val port = (node["port"] as? Int)?.toString() ?: return null
            val u = if (node.containsKey("username")) node["username"] as? String ?: return null else ""
            val p = if (node.containsKey("password")) node["password"] as? String ?: return null else ""
            return ManualSocksNode(name,host,port,u,p)
        }
    }
}
