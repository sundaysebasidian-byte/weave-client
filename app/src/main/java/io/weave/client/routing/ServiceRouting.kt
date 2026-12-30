package io.weave.client.routing

import android.content.Context
import io.weave.client.data.ProfileRecord
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.subscription.SafeSubscriptionFetcher
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

typealias ServiceExits = Map<ServiceCategory, RouteTarget>

internal object ServiceExitCodec {
    fun encodeTarget(target: RouteTarget): JSONObject = JSONObject().put("kind", target.kind.name)
        .put("label", target.label).put("subscription", target.subscriptionId).put("node", target.nodeId).put("group", target.groupId)

    fun decodeTarget(item: JSONObject): RouteTarget {
        fun text(key: String) = if (item.has(key)) item.getString(key) else null
        return RouteTarget(RouteKind.valueOf(item.getString("kind")), text("label").orEmpty(),
            subscriptionId = text("subscription"), nodeId = text("node"), groupId = text("group"))
    }

    fun encode(exits: ServiceExits) = JSONObject().apply {
        exits.forEach { (category, target) ->
            put(category.id, encodeTarget(target))
        }
    }

    fun decode(json: JSONObject): ServiceExits = buildMap {
        for (category in ServiceCategory.entries) {
            val item = json.optJSONObject(category.id) ?: continue
            put(category, decodeTarget(item))
        }
    }
}

internal class ServiceExitStore(context: Context) {
    private val record = ProfileRecord(context, "service_exits_v1")

    fun book(): ServiceBook = record.read()?.getJSONObject("exits")?.let(ServiceBook::decode) ?: ServiceBook()

    fun save(book: ServiceBook) =
        record.write(book.takeIf { it != ServiceBook() }?.let { JSONObject().put("exits", it.encode()) })

    fun read(): ServiceExits = book().exits
    fun save(exits: ServiceExits) = save(book().copy(exits = exits))
}

/** The bundled lists, or a downloaded version with the one before it kept for going back. */
internal class ServiceCatalogStore(
    context: Context,
    private val fetcher: SafeSubscriptionFetcher = SafeSubscriptionFetcher(
        maxBytes = 1024 * 1024,
        resolver = io.weave.client.subscription.SubscriptionDNSResolver.forContext(context)::resolve,
    ),
) {
    private val app = context.applicationContext
    private val directory = File(app.noBackupFilesDir, "services")
    private val current = File(directory, "current.txt")
    private val publication = ServiceCatalogPublication(directory)

    class Snapshot(val catalog: ServiceCatalog, val downloaded: Boolean)

    fun read(): Snapshot {
        // Unreadable data must not stop the VPN while an intact copy is part of the app.
        if (current.exists()) runCatching { ServiceCatalog.parse(current.readText()) }.getOrNull()?.let { return Snapshot(it, true) }
        return Snapshot(bundled(), false)
    }

    private fun bundled() = ServiceCatalog.parse(app.assets.open("services/catalog.txt").bufferedReader().use { it.readText() })

    suspend fun update(): Snapshot = withContext(Dispatchers.IO) {
        val permits = Semaphore(4)
        suspend fun fetchAll(kind: String, names: List<String>): List<String> = coroutineScope {
            names.map { name ->
                async { permits.withPermit { fetcher.fetch("$SOURCE/$kind/$name.list", adaptMainSubscription = false).body.lines() } }
            }.awaitAll().flatten().filter(String::isNotBlank)
        }
        val next = coroutineScope {
            val domains = ServiceCategory.entries.map { async { it to fetchAll("geosite", it.sites) } }
            val networks = ServiceCategory.entries.filter { it.addresses.isNotEmpty() }.map { async { it to fetchAll("geoip", it.addresses) } }
            ServiceCatalog.of(LocalDate.now(ZoneOffset.UTC).toString(), domains.awaitAll().toMap(), networks.awaitAll().toMap(), read().catalog)
        }
        publication.publish(next.write())
        Snapshot(next, true)
    }

    /** Back to the version before the last update, and from there to the bundled one. */
    fun rollBack(): Snapshot {
        publication.rollBack()
        return read()
    }

    private companion object {
        const val SOURCE = "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/meta/geo"
    }
}

internal object ServiceRuleCompiler {
    private fun provider(category: ServiceCategory, networks: Boolean) = "$PREFIX${category.id}${if (networks) "_ip" else ""}"

    /** The category behind a provider name of this compiler, as the core reports it for a connection. */
    fun category(provider: String): ServiceCategory? =
        if (provider.startsWith(PREFIX)) ServiceCategory.of(provider.removePrefix(PREFIX).removeSuffix("_ip")) else null

    /** Members of a `rule-providers:` block. Catalog entries were validated and need no escapes. */
    fun providers(categories: Collection<ServiceCategory>, catalog: ServiceCatalog): String = buildString {
        fun block(category: ServiceCategory, behavior: String, networks: Boolean, entries: List<String>) {
            if (entries.isEmpty()) return
            append("  ").append(provider(category, networks)).append(":\n    type: inline\n    behavior: ").append(behavior).append("\n    payload:\n")
            entries.forEach { append("      - \"").append(it).append("\"\n") }
        }
        for (category in categories) {
            block(category, "domain", false, catalog.domains(category))
            block(category, "ipcidr", true, catalog.networks(category))
        }
    }

    /** [exits] are names of outbounds in the same configuration. */
    fun rules(exits: Map<ServiceCategory, String>, catalog: ServiceCatalog): List<String> = buildList {
        for (category in ServiceCategory.entries) {
            val exit = exits[category] ?: continue
            add("RULE-SET,${provider(category, false)},$exit")
            // Never resolve a domain only to compare its address.
            if (catalog.networks(category).isNotEmpty()) add("RULE-SET,${provider(category, true)},$exit,no-resolve")
        }
    }

    private const val PREFIX = "weave_svc_"
}

/** What a category does not decide although its list contains the domain. */
internal class ServiceConflict(val category: ServiceCategory, val winner: ServiceCategory?, val count: Int, val example: String)

internal object ServiceConflicts {
    /** Only differences in the outcome count: two categories with the same exit do not conflict. */
    fun find(exits: ServiceExits, catalog: ServiceCatalog, localRules: List<LocalRouteRule>): List<ServiceConflict> = buildList {
        val rules = localRules.filter { it.enabled && it.type in DOMAIN_RULES }
        val chosen = ServiceCategory.entries.filter(exits::containsKey)
        chosen.forEachIndexed { position, category ->
            val target = exits.getValue(category)
            val differs = BooleanArray(position) { index -> !sameExit(exits.getValue(chosen[index]), target) }
            val covered = LinkedHashMap<ServiceCategory?, Coverage>()
            fun record(winner: ServiceCategory?, host: String) {
                val current = covered[winner]
                if (current == null) covered[winner] = Coverage(host) else current.count++
            }
            for (entry in catalog.domains(category)) {
                val host = entry.removePrefix("+.")
                val rule = LocalRuleMatcher.firstMatch(host, null, rules)
                if (rule != null) {
                    if (!sameExit(rule, target)) record(null, host)
                    continue
                }
                // Check the same first matching category, even when it has this exit.
                // No per-domain prefix list, route-object copies, or retained host list.
                for (index in 0 until position) {
                    val earlier = chosen[index]
                    if (catalog.match(earlier, host) == null) continue
                    if (differs[index]) record(earlier, host)
                    break
                }
            }
            covered.forEach { (winner, value) -> add(ServiceConflict(category, winner, value.count, value.example)) }
        }
    }

    private class Coverage(val example: String, var count: Int = 1)

    fun sameExit(a: RouteTarget, b: RouteTarget) = a.copy(label = "") == b.copy(label = "")

    fun sameExit(rule: LocalRouteRule, target: RouteTarget) = when {
        rule.groupId != null -> target.kind == RouteKind.GROUP && target.groupId == rule.groupId
        rule.action == LocalRuleAction.DIRECT -> target.kind == RouteKind.DIRECT
        rule.action == LocalRuleAction.REJECT -> target.kind == RouteKind.BLOCK
        else -> false
    }

    private val DOMAIN_RULES = setOf(LocalRuleType.DOMAIN, LocalRuleType.DOMAIN_SUFFIX, LocalRuleType.DOMAIN_KEYWORD)
}
