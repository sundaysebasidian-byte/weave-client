package io.weave.client.core.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.data.HotspotSettings
import io.weave.client.data.HotspotStore
import io.weave.client.data.crossProcessPreferences
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomProxyGroupStore
import io.weave.client.routing.CustomProxyGroupValidator
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRouteRuleStore
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import io.weave.client.routing.NodeRef
import io.weave.client.routing.ServiceCategory
import io.weave.client.routing.ServiceExitStore
import io.weave.client.subscription.ClashYamlCodec
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Service exits, the configuration override and duplicate nodes, validated by the bundled core. No VPN and no traffic. */
class RoutingExtrasConfigTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    private class Fixture(val context: Context) {
        val store = SubscriptionSecretStore(context)
        val parser = SubscriptionPayloadParser()
        val assembler = MihomoConfigAssembler(context, secretStore = store)
        fun subscription(name: String, vararg nodes: String) = parser.normalizeForMihomo("proxies:\n" + nodes.joinToString("\n") { "  - {$it}" })
            .let { store.save(name, "local://file", it, parser.parse(it)) }
        fun assemble(preferences: NetworkPreferences = NetworkPreferences(), withOverride: Boolean = true) =
            assembler.assemble(emptyList(), RoutingMode.RULE, RouteTarget(RouteKind.AUTO, "", subscriptionId = store.list().first().id), networkPreferences = preferences, withOverride = withOverride)
    }

    private fun isolated(block: suspend (Fixture) -> Unit) {
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "extras-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = root
            override fun getApplicationInfo() = ApplicationInfo(app.applicationInfo).apply { dataDir = root.absolutePath }
        }
        try { runBlocking { block(Fixture(context)) } } finally { root.deleteRecursively() }
    }

    private suspend fun accepted(yaml: String): Map<String, Any?> {
        MihomoEngineAdapter(app).validate(yaml).getOrThrow()
        return ClashYamlCodec.read(yaml)
    }
    private fun Map<String, Any?>.rules() = (get("rules") as List<*>).map(Any?::toString)
    private fun Map<String, Any?>.group(name: String) = (get("proxy-groups") as List<*>).map { it as Map<*, *> }.single { it["name"] == name }

    @Test fun serviceExitsFollowLocalRulesAndAMissingExitBlocks() = isolated { f ->
        val saved = f.subscription("One", "name: Alpha, type: socks5, server: 127.0.0.1, port: 1080")
        val group = CustomProxyGroup(name = "Family", members = listOf(NodeRef(saved.id, saved.nodes.single().id)))
        CustomProxyGroupStore(f.context).save(listOf(group))
        LocalRouteRuleStore(f.context).edit { listOf(LocalRouteRule(type = LocalRuleType.DOMAIN, value = "chatgpt.com", action = LocalRuleAction.DIRECT)) }
        val exits = ServiceExitStore(f.context)
        assertFalse("weave_svc_" in f.assemble().yaml)
        exits.save(mapOf(
            ServiceCategory.AI to RouteTarget(RouteKind.GROUP, "Family", groupId = group.id),
            ServiceCategory.MESSAGING to RouteTarget(RouteKind.DIRECT, ""),
            ServiceCategory.STREAMING to RouteTarget(RouteKind.FIXED, "Gone", subscriptionId = saved.id, nodeId = "missing"),
        ))
        val rules = accepted(f.assemble().yaml).rules()
        val local = rules.indexOfFirst { it.startsWith("DOMAIN,chatgpt.com,") }
        val ai = rules.indexOf("RULE-SET,weave_svc_ai,${CustomProxyGroupValidator.groupName(group.id)}")
        assertTrue(rules.toString().take(2000), local >= 0 && ai > local)
        assertTrue("RULE-SET,weave_svc_messaging_ip,DIRECT,no-resolve" in rules)
        assertTrue("RULE-SET,weave_svc_streaming,REJECT" in rules)
        assertTrue(rules.none { "weave_svc_games" in it })
        assertTrue(rules.last().startsWith("MATCH,"))
    }

    @Test fun customServiceAndScopedHostUseValidatedExits() = isolated { f ->
        f.subscription("One", "name: Relay, type: socks5, server: 192.0.2.1, port: 1080")
        val row = io.weave.client.routing.CustomService(java.util.UUID.randomUUID().toString(), "Example", ServiceCategory.GAMES,
            listOf("example.org", "192.0.2.0/24"), RouteTarget(RouteKind.FIXED, "Gone", "gone", "gone"))
        ServiceExitStore(f.context).save(io.weave.client.routing.ServiceBook(custom = listOf(row)))
        val local = LocalRouteRule(type = LocalRuleType.DOMAIN, value = "api.example.org", action = LocalRuleAction.DIRECT)
        LocalRouteRuleStore(f.context).save(listOf(local))
        val host = io.weave.client.routing.AppDomainRule("org.example.app", "192.0.2.5/32",
            io.weave.client.routing.DestinationAction.REJECT, type = LocalRuleType.IP_CIDR)
        val assembled = f.assembler.assemble(emptyList(), RoutingMode.RULE,
            RouteTarget(RouteKind.AUTO, "", subscriptionId = f.store.list().first().id), packageUids = mapOf(host.app to 10123),
            profile = io.weave.client.routing.ActiveNetworkProfile(rules = listOf(host)))
        val rules = accepted(assembled.yaml).rules()
        assertEquals(listOf(local.id), assembled.localRuleIds)
        assertEquals("DOMAIN,api.example.org,DIRECT", rules[assembled.firstLocalRule])
        assertTrue(rules.indexOf("DOMAIN-SUFFIX,example.org,REJECT") > assembled.firstLocalRule)
        assertTrue("IP-CIDR,192.0.2.0/24,REJECT,no-resolve" in rules)
        assertTrue(host.compile(10123, emptySet()) in rules)
    }

    @Test fun theHotspotUsesItsOwnExitAndAMissingOneBlocks() = isolated { f ->
        val saved = f.subscription("One", "name: Alpha, type: socks5, server: 127.0.0.1, port: 1080", "name: Beta, type: socks5, server: 127.0.0.1, port: 1081")
        val hotspot = HotspotStore(f.context)
        suspend fun exit() = accepted(f.assemble().yaml).rules().singleOrNull { it.startsWith("IN-NAME,weave-hotspot,") }?.substringAfterLast(',')
        assertEquals(null, exit())
        hotspot.write(HotspotSettings(enabled = true, node = NodeRef(saved.id, saved.nodes.last().id)))
        assertEquals("node.${saved.id}.${saved.nodes.last().id}", exit())
        val group = CustomProxyGroup(name = "Family", members = listOf(NodeRef(saved.id, saved.nodes.first().id)))
        CustomProxyGroupStore(f.context).save(listOf(group))
        hotspot.write(HotspotSettings(enabled = true, groupId = group.id))
        assertEquals(CustomProxyGroupValidator.groupName(group.id), exit())
        hotspot.write(HotspotSettings(enabled = true, node = NodeRef(saved.id, "missing")))
        assertEquals("REJECT", exit())
    }

    @Test fun malformedPersistedHotspotExitDoesNotBecomeInheritedRoute() = isolated { f ->
        val saved = f.subscription("One", "name: Alpha, type: socks5, server: 127.0.0.1, port: 1080")
        val hotspot = HotspotStore(f.context)
        val preferences = f.context.crossProcessPreferences(HotspotStore.PREFERENCES)
        hotspot.write(HotspotSettings(enabled = true, node = NodeRef(saved.id, saved.nodes.first().id)))
        assertTrue(hotspot.read().enabled)
        assertTrue(preferences.edit().remove("node_id").commit())
        assertEquals(HotspotSettings(), hotspot.read())
        assertFalse(accepted(f.assemble().yaml).rules().any { it.startsWith("IN-NAME,weave-hotspot,") })
        hotspot.write(HotspotSettings(enabled = true))
        assertTrue(hotspot.read().enabled)
        assertTrue(preferences.edit().putLong("limit", -1).commit())
        assertEquals(HotspotSettings(), hotspot.read())
    }

    @Test fun anOverrideSurvivesASubscriptionUpdateAndAnswersBeforeOtherRules() = isolated { f ->
        val saved = f.subscription("Airport", "name: Alpha, type: socks5, server: 127.0.0.1, port: 1080")
        ServiceExitStore(f.context).save(mapOf(ServiceCategory.AI to RouteTarget(RouteKind.DIRECT, "")))
        LocalRouteRuleStore(f.context).edit { listOf(LocalRouteRule(type = LocalRuleType.DOMAIN, value = "local.example", action = LocalRuleAction.DIRECT)) }
        val overrides = ConfigOverrideStore(f.context)
        overrides.save(ConfigOverrideStore.Saved("""
            tcp-concurrent: true
            dns: {prefer-h3: true, fake-ip-filter: ["+.console.example"], nameserver-policy: {"+.corp.example": "https://dns.example/dns-query"}}
            hosts: {nas.example: 192.168.1.9}
            proxies: [{name: Home, type: socks5, server: 127.0.0.1, port: 1081}]
            proxy-groups: [{name: Fast, type: url-test, use: [Airport], proxies: [Home]}, {name: All, type: select, include-all: true}]
            rule-providers: {mine: {type: inline, behavior: domain, payload: ["+.mine.example"]}}
            rules: ["RULE-SET,mine,Fast", "AND,((DOMAIN,a.example),(NETWORK,UDP)),All", "GEOIP,CN,DIRECT,no-resolve"]
        """.trimIndent(), true))
        repeat(2) { round ->
            val config = accepted(f.assemble().yaml)
            val rules = config.rules()
            val own = rules.indexOf("RULE-SET,own.mine,own.Fast")
            assertTrue(own >= 0 && own < rules.indexOfFirst { it.startsWith("DOMAIN,local.example,") })
            assertTrue(own < rules.indexOfFirst { "weave_svc_ai" in it })
            assertEquals(listOf("own.Home"), config.group("own.Fast")["proxies"])
            assertEquals(1, (config.group("own.All")["use"] as List<*>).size)
            if (round == 0) {
                val next = f.parser.normalizeForMihomo("proxies:\n  - {name: Beta, type: socks5, server: 127.0.0.1, port: 1090}")
                f.store.save("Airport", "local://file", next, f.parser.parse(next), id = saved.id)
            } else assertTrue("Beta" in f.assemble().yaml)
        }
        assertFalse("own." in f.assemble(withOverride = false).yaml)
        overrides.save(requireNotNull(overrides.read()).copy(enabled = false))
        assertFalse("own." in accepted(f.assemble().yaml).toString())
    }

    @Test fun anOverrideThatNoLongerFitsStopsInsteadOfBeingDropped() = isolated { f ->
        f.subscription("Airport", "name: Alpha, type: socks5, server: 127.0.0.1, port: 1080")
        ConfigOverrideStore(f.context).save(ConfigOverrideStore.Saved("proxy-groups: [{name: A, type: select, use: [Renamed]}]", true))
        val failure = try { f.assemble(); null } catch (error: Exception) { error }
        if (failure == null) fail("The override was ignored")
        assertTrue(failure.toString(), io.weave.client.core.vpn.RuntimeFailure.OVERRIDE_CONFIGURATION.message in failure?.message.orEmpty())
        f.assemble(withOverride = false)
    }

    @Test fun duplicatesLeaveOnlyTheSharedSelection() = isolated { f ->
        val same = "type: socks5, server: 127.0.0.1, port: 1080"
        f.subscription("One", "name: Alpha, $same", "name: Solo, type: socks5, server: 127.0.0.1, port: 1081")
        f.subscription("Two", "name: \"Alpha+ (copy)\", $same", "name: Other, type: socks5, server: 127.0.0.1, port: 1082")
        val found = f.assembler.duplicateNodes().single()
        assertEquals(setOf("Alpha", "Alpha+ (copy)"), setOf(found.keptName, found.name))
        val cross = NetworkPreferences(strategyScope = StrategyScope.CROSS_SUBSCRIPTION)
        assertFalse(accepted(f.assemble(cross).yaml).group("WEAVE-CROSS-AUTO").containsKey("exclude-filter"))
        val merged = accepted(f.assemble(cross.copy(mergeDuplicates = true)).yaml)
        val filter = Regex(merged.group("WEAVE-CROSS-AUTO")["exclude-filter"].toString())
        // The core matches the name after it has added the provider's prefix.
        val names = (merged["proxy-providers"] as Map<*, *>).values.map { it as Map<*, *> }.flatMap { provider ->
            val prefix = (provider["override"] as Map<*, *>)["additional-prefix"]
            (provider["payload"] as List<*>).map { "$prefix${(it as Map<*, *>)["name"]}" }
        }
        // Every node stays available; one of the two is only left out of the shared test.
        assertEquals(4, names.size)
        assertEquals(1, names.count(filter::containsMatchIn))
    }
}
