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
        put("rules", JSONArray().apply {
            for (rule in p.appRules) put(JSONObject().put("app", rule.app).put("link", rule.link.name)
                .put("domain", rule.domain).put("action", rule.action.name).put("group", rule.group).put("until", rule.until))
        })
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
        return NetworkProfiles(
            scenes.keys().asSequence().associate { key ->
                val item = scenes.getJSONObject(key)
                LinkClass.valueOf(key) to NetworkScene(AutomaticStrategy.valueOf(item.getString("strategy")),
                    item.resolver("dns"), StrategyScope.valueOf(item.getString("scope")),
                    item.getBoolean("domestic"), item.getInt("interval"))
            },
            List(rules.length()) {
                val item = rules.getJSONObject(it)
                AppDomainRule(item.getString("app"), item.getString("domain"), DestinationAction.valueOf(item.getString("action")),
                    LinkClass.valueOf(item.getString("link")), if (item.has("group")) item.getString("group") else null,
                    item.getLong("until"))
            },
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
        Snapshot(data, epoch, saved)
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
