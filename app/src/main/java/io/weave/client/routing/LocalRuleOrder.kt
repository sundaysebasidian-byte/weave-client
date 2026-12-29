package io.weave.client.routing

internal data class LocalRulePrecedence(val earlierIndex: Int, val fullyCovered: Boolean)

/** Compare only the local rule tier. No DNS, external data or runtime claims. */
internal object LocalRuleOrder {
    fun explain(rules: List<LocalRouteRule>): Map<String, LocalRulePrecedence> = buildMap {
        if (rules.size >= 128) {
            val kind = rules.firstOrNull { it.enabled }?.type
            if ((kind == LocalRuleType.DOMAIN || kind == LocalRuleType.EXPRESSION) &&
                rules.all { !it.enabled || it.type == kind }
            ) {
                val first = HashMap<String, Int>()
                rules.forEachIndexed { index, rule ->
                    if (rule.enabled) {
                        val previous = first[rule.value]
                        if (previous == null) first[rule.value] = index
                        else put(rule.id, LocalRulePrecedence(previous, true))
                    }
                }
                return@buildMap
            }
        }
        val earlier = mutableListOf<Predicate>()
        rules.forEachIndexed { index, rule ->
            if (!rule.enabled) return@forEachIndexed
            val current = Predicate(index, rule)
            var hint: LocalRulePrecedence? = null
            for (previous in earlier) {
                val i = previous.index
                if (previous.covers(current)) {
                    hint = LocalRulePrecedence(i, true)
                    break
                }
                if (hint == null && (rule.action != previous.rule.action || rule.groupId != previous.rule.groupId) &&
                    (current.covers(previous) || previous.intersectsService(current))) hint = LocalRulePrecedence(i, false)
            }
            if (hint != null) put(rule.id, hint)
            if (hint?.fullyCovered != true) earlier.add(current)
        }
    }

    private class Predicate(val index: Int, val rule: LocalRouteRule) {
        private val service = rule.value.takeIf { rule.type == LocalRuleType.DOMAIN_SERVICE }?.let(DomainService::parse)
        private val v4 = rule.value.takeIf { rule.type == LocalRuleType.IP_CIDR }?.let(LocalRouteRuleValidator::parseIpv4Cidr)
        private val v6 = rule.value.takeIf { rule.type == LocalRuleType.IP_CIDR6 }?.let(LocalRouteRuleValidator::parseIpv6Cidr)
        private val host = service?.host ?: rule.value
        private val subtree = service?.subtree == true || rule.type == LocalRuleType.DOMAIN_SUFFIX
        private val domain = service != null || rule.type == LocalRuleType.DOMAIN || rule.type == LocalRuleType.DOMAIN_SUFFIX

        private fun coversHost(other: Predicate) = domain && other.domain &&
            (if (subtree) domainSuffixMatches(other.host, host) else !other.subtree && host == other.host)

        fun intersectsService(other: Predicate): Boolean = service != null && other.service != null &&
            (coversHost(other) || other.coversHost(this)) &&
            (service.transport.covers(other.service.transport) || other.service.transport.covers(service.transport)) &&
            service.first <= other.service.last && other.service.first <= service.last

        fun covers(other: Predicate): Boolean = when (rule.type) {
            LocalRuleType.EXPRESSION -> other.rule.type == rule.type && rule.value == other.rule.value
            LocalRuleType.DOMAIN_SERVICE -> service != null && other.service != null &&
                coversHost(other) && service.transport.covers(other.service.transport) &&
                other.service.first >= service.first && other.service.last <= service.last
            LocalRuleType.DOMAIN, LocalRuleType.DOMAIN_SUFFIX -> coversHost(other)
            LocalRuleType.DOMAIN_KEYWORD -> (other.domain || other.rule.type == rule.type) && rule.value in other.host
            LocalRuleType.IP_CIDR -> v4 != null && other.v4 != null &&
                other.v4.mask and v4.mask == v4.mask && other.v4.network and v4.mask == v4.network
            LocalRuleType.IP_CIDR6 -> v6 != null && other.v6 != null && v6.mask.indices.all { i ->
                val mask = v6.mask[i].toInt()
                other.v6.mask[i].toInt() and mask == mask && other.v6.network[i].toInt() and mask == v6.network[i].toInt()
            }
        }
    }
}
