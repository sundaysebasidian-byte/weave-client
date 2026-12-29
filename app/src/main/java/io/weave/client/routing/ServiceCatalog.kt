package io.weave.client.routing

/**
 * Overseas services that can have an exit of their own. Lists overlap, so the first category in
 * this order wins. The names are those of MetaCubeX/meta-rules-dat; `tools/build-service-catalog.py`
 * reads them from here.
 */
enum class ServiceCategory(val id: String, val sites: List<String>, val addresses: List<String>) {
    AI("ai", listOf("category-ai-!cn"), listOf()),
    MESSAGING("messaging", listOf("telegram", "whatsapp", "signal", "line", "discord"), listOf("telegram")),
    STREAMING("streaming", listOf("youtube", "netflix", "disney", "hbo", "primevideo", "hulu", "spotify", "twitch", "bahamut", "abema", "dazn"), listOf("netflix")),
    SOCIAL("social", listOf("facebook", "instagram", "twitter", "reddit", "linkedin", "tiktok"), listOf("facebook", "twitter")),
    GAMES("games", listOf("category-games-!cn"), listOf()),
    DEVELOPMENT("development", listOf("github", "gitlab", "docker", "npmjs", "python", "stackexchange"), listOf());

    companion object {
        fun of(id: String): ServiceCategory? = entries.firstOrNull { it.id == id }
    }
}

/** The domains and networks of every category at one point in time. */
class ServiceCatalog private constructor(
    /** ISO date of the data, not of the download. */
    val date: String,
    private val domains: Map<ServiceCategory, List<String>>,
    private val networks: Map<ServiceCategory, List<String>>,
) {
    private val index: Map<ServiceCategory, Set<String>> by lazy { domains.mapValues { it.value.toHashSet() } }

    fun domains(category: ServiceCategory): List<String> = domains.getValue(category)
    fun networks(category: ServiceCategory): List<String> = networks[category].orEmpty()

    /** The entry of [category] that covers [host], as the core would match it. */
    fun match(category: ServiceCategory, host: String): String? {
        val entries = index.getValue(category)
        val name = host.trim().trimEnd('.').lowercase()
        if (name in entries) return name
        var rest = name
        while (rest.isNotEmpty()) {
            if ("+.$rest" in entries) return "+.$rest"
            rest = rest.substringAfter('.', "")
        }
        return null
    }

    fun matchAddress(category: ServiceCategory, ip: String): String? {
        val v4 = LocalRouteRuleValidator.parseIpv4Address(ip, ip.length)
        val v6 = if (v4 == null) LocalRouteRuleValidator.parseIpv6Address(ip) else null
        return networks(category).firstOrNull { networkContains(it, v4, v6) }
    }

    fun write(): String = buildString {
        appendLine(HEADER)
        appendLine("date $date")
        for (category in ServiceCategory.entries) {
            appendLine("@${category.id}")
            domains(category).forEach(::appendLine)
            if (networks(category).isNotEmpty()) {
                appendLine("@${category.id}/ip")
                networks(category).forEach(::appendLine)
            }
        }
    }

    companion object {
        private const val HEADER = "weave-services 1"
        private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

        /** Rejects a list that shrank to less than half: that is a broken download, not an update. */
        fun of(date: String, domains: Map<ServiceCategory, List<String>>, networks: Map<ServiceCategory, List<String>>, previous: ServiceCatalog? = null): ServiceCatalog {
            require(DATE.matches(date))
            val next = ServiceCatalog(
                date,
                ServiceCategory.entries.associateWith { RuleSetParser.parse(domains.getValue(it).joinToString("\n"), RuleSetBehavior.DOMAIN) },
                ServiceCategory.entries.filter { it.addresses.isNotEmpty() }
                    .associateWith { RuleSetParser.parse(networks.getValue(it).joinToString("\n"), RuleSetBehavior.IPCIDR) },
            )
            if (previous != null) for (category in ServiceCategory.entries) {
                if (next.domains(category).size * 2 < previous.domains(category).size ||
                    next.networks(category).size * 2 < previous.networks(category).size
                ) throw RuleSetException("服务分类数据不完整")
            }
            return next
        }

        fun parse(text: String): ServiceCatalog {
            val lines = text.lines()
            require(lines.firstOrNull() == HEADER)
            val sections = HashMap<String, ArrayList<String>>()
            var section: ArrayList<String>? = null
            for (line in lines.drop(2)) when {
                line.startsWith('@') -> section = sections.getOrPut(line.drop(1)) { ArrayList() }
                line.isNotEmpty() -> requireNotNull(section).add(line)
            }
            return of(
                lines[1].removePrefix("date "),
                ServiceCategory.entries.associateWith { sections[it.id].orEmpty() },
                ServiceCategory.entries.associateWith { sections["${it.id}/ip"].orEmpty() },
            )
        }
    }
}

internal fun networkContains(entry: String, v4: Int?, v6: ByteArray?): Boolean =
    if (v4 != null) LocalRouteRuleValidator.parseIpv4Cidr(entry)?.let { v4 and it.mask == it.network } == true
    else v6 != null && LocalRouteRuleValidator.parseIpv6Cidr(entry)?.let { cidr ->
        v6.indices.all { (v6[it].toInt() and cidr.mask[it].toInt()) == cidr.network[it].toInt() }
    } == true
