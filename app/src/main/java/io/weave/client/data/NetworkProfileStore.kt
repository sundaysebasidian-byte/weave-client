package io.weave.client.data

import android.content.Context
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.StrategyScope
import io.weave.client.routing.AppDomainRule
import io.weave.client.routing.DestinationAction
import io.weave.client.routing.DnsOverride
import io.weave.client.routing.LinkClass
import io.weave.client.routing.NetworkProfiles
import io.weave.client.routing.NetworkScene
import io.weave.client.routing.LocalRuleType
import io.weave.client.routing.RuleClock
import io.weave.client.routing.remaining
import io.weave.client.security.AndroidKeystoreSecretBox
import org.json.JSONArray
import org.json.JSONObject

internal object NetworkProfileCodec {
    fun encode(p: NetworkProfiles) = JSONObject().apply {
        put("version", 1)
        put("scenes", JSONObject().apply {
            p.scenes.forEach { (link, scene) ->
                put(link.name, JSONObject().put("strategy", scene.strategy.name).put("dns", scene.dns?.name)
                    .put("scope", scene.scope.name).put("domestic", scene.domesticDirect).put("interval", scene.intervalSeconds))
            }
        })
        // A legacy reader must never widen an exact host to a suffix or interpret an IP as a domain.
        val legacy = JSONArray()
        val extra = JSONArray()
        p.appRules.forEachIndexed { index, rule ->
            val item = JSONObject().put("app", rule.app).put("link", rule.link.name)
                .put("domain", rule.domain).put("action", rule.action.name).put("group", rule.group).put("until", rule.until)
            rule.created?.let { item.put("wall", it.wall).put("elapsed", it.elapsed).put("boot", it.boot) }
            rule.pinned?.let { item.put("pinned", io.weave.client.routing.ServiceExitCodec.encodeTarget(it)) }
            if (rule.type == LocalRuleType.DOMAIN_SUFFIX && rule.app.isNotEmpty() && rule.pinned == null && rule.created == null) legacy.put(item)
            else extra.put(item.put("type", rule.type.name).put("index", index))
        }
        put("rules", legacy)
        if (extra.length() > 0) put("scoped", extra)
        put("dns", JSONArray().apply {
            for (row in p.dns) put(JSONObject().put("domain", row.domain).put("resolver", row.resolver?.name)
                .put("real", row.realAddress).put("servers", row.servers.ifEmpty { null }))
        })
        put("url", p.healthUrl)
        put("tolerance", p.tolerance)
        put("night", p.quietHours)
        put("quietStart", p.quietStart)
        put("quietEnd", p.quietEnd)
        put("sample", p.sampleMiB)
    }

    fun decode(value: JSONObject): NetworkProfiles {
        require(value.getInt("version") == 1)
        val scenes = value.getJSONObject("scenes")
        val rules = value.getJSONArray("rules")
        val dns = value.getJSONArray("dns")
        require(rules.length() <= NetworkProfiles.MAX_APP_RULES && dns.length() <= NetworkProfiles.MAX_DNS_RULES)
        fun decodeRule(item: JSONObject, type: LocalRuleType) =
            AppDomainRule(item.getString("app"), item.getString("domain"), DestinationAction.valueOf(item.getString("action")),
                LinkClass.valueOf(item.getString("link")), if (item.has("group")) item.getString("group") else null,
                item.getLong("until"), if (item.has("wall")) RuleClock(item.getLong("wall"), item.getLong("elapsed"),
                    item.getInt("boot")) else null, type,
                item.optJSONObject("pinned")?.let(io.weave.client.routing.ServiceExitCodec::decodeTarget))
        val all = MutableList(rules.length()) { decodeRule(rules.getJSONObject(it), LocalRuleType.DOMAIN_SUFFIX) }
        if (value.has("scoped")) {
            val extra = value.getJSONArray("scoped")
            require(extra.length() <= NetworkProfiles.MAX_APP_RULES - all.size)
            repeat(extra.length()) {
                val row = extra.getJSONObject(it)
                all.add(row.getInt("index"), decodeRule(row, LocalRuleType.valueOf(row.getString("type"))))
            }
        }
        return NetworkProfiles(
            scenes.keys().asSequence().associate { key ->
                val item = scenes.getJSONObject(key)
                LinkClass.valueOf(key) to NetworkScene(AutomaticStrategy.valueOf(item.getString("strategy")),
                    item.resolver("dns"), StrategyScope.valueOf(item.getString("scope")),
                    item.getBoolean("domestic"), item.getInt("interval"))
            },
            all,
            List(dns.length()) {
                val item = dns.getJSONObject(it)
                DnsOverride(item.getString("domain"), item.resolver("resolver"), item.getBoolean("real"),
                    if (item.has("servers")) item.getString("servers") else "")
            },
            value.getString("url"), value.getInt("tolerance"), value.getBoolean("night"), value.getInt("sample"),
            if (value.has("quietStart")) value.getInt("quietStart") else 23,
            if (value.has("quietEnd")) value.getInt("quietEnd") else 7,
        )
    }

    private fun JSONObject.resolver(key: String) = if (has(key)) DnsProfile.valueOf(getString(key)) else null
}

internal class NetworkProfileStore(context: Context) {
    private val app = context.applicationContext
    private val box = AndroidKeystoreSecretBox()
    private val prefs get() = app.crossProcessPreferences(RUNTIME_SETTINGS_NAME)
    data class Snapshot(val profiles: NetworkProfiles, val epoch: String, val revision: String?)

    fun read(): Snapshot = ProfileStorage.access(app) {
        val epoch = ProfileStorage.restoreEpoch(app)
        val saved = prefs.getString(KEY, null)
        val json = saved?.let { JSONObject(box.decrypt(it, aad).decodeToString()) }
        val data = if (json != null && json.getString("epoch") == epoch) NetworkProfileCodec.decode(json) else NetworkProfiles()
        val snapshot = Snapshot(data, epoch, saved)
        if (data.appRules.none { it.until > 0 }) return@access snapshot
        val clock = RuleClock.now(app)
        val active = data.appRules.mapNotNull { rule ->
            when {
                rule.until == 0L -> rule
                rule.remaining(clock) == 0L -> null
                rule.created != null -> rule
                // Bound pre-0.8.23 wall-only timers once, including after clock changes.
                else -> rule.copy(created = clock, until = minOf(rule.until, clock.wall + 3_600_000))
            }
        }
        if (active == data.appRules) snapshot else saveWithReceipt(snapshot, data.copy(appRules = active))
    }

    fun save(expected: Snapshot, next: NetworkProfiles) {
        saveWithReceipt(expected, next)
    }

    fun saveWithReceipt(expected: Snapshot, next: NetworkProfiles): Snapshot = ProfileStorage.withCurrentEpoch(app, expected.epoch) {
        check(prefs.getString(KEY, null) == expected.revision)
        val content = NetworkProfileCodec.encode(next).put("epoch", expected.epoch)
        val encrypted = box.encrypt(content.toString().encodeToByteArray(), aad)
        check(prefs.edit().putString(KEY, encrypted).commit())
        Snapshot(next, expected.epoch, encrypted)
    }

    private companion object {
        const val KEY = "network_profiles_v1"
        val aad = KEY.encodeToByteArray()
    }
}
