package io.weave.client.routing

import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceRoutingTest {
    private val bundled = ServiceCatalog.parse(File("src/main/assets/services/catalog.txt").readText())
    private val direct = RouteTarget(RouteKind.DIRECT, "")
    private val first = RouteTarget(RouteKind.FIXED, "One", subscriptionId = "s", nodeId = "1")
    private val second = RouteTarget(RouteKind.FIXED, "Two", subscriptionId = "s", nodeId = "2")

    private fun catalog(domains: Map<ServiceCategory, List<String>>, previous: ServiceCatalog? = null) = ServiceCatalog.of(
        "2027-01-02",
        ServiceCategory.entries.associateWith { domains[it] ?: listOf("+.${it.id}.example") },
        ServiceCategory.entries.associateWith { listOf("192.0.2.0/24", "2001:db8::/32") }, previous,
    )

    @Test fun bundledListsCoverWellKnownServicesAndSurviveAWriteAndRead() {
        fun match(category: ServiceCategory, vararg hosts: String) = hosts.forEach { assertNotNull(it, bundled.match(category, it)) }
        match(ServiceCategory.AI, "chatgpt.com", "api.openai.com", "claude.ai")
        match(ServiceCategory.MESSAGING, "web.telegram.org", "discord.com", "signal.org")
        match(ServiceCategory.STREAMING, "www.youtube.com", "netflix.com", "open.spotify.com")
        match(ServiceCategory.SOCIAL, "x.com", "www.reddit.com", "instagram.com")
        match(ServiceCategory.GAMES, "store.steampowered.com")
        match(ServiceCategory.DEVELOPMENT, "github.com", "registry.npmjs.org")
        for (category in ServiceCategory.entries) assertNull(bundled.match(category, "example.com"))
        val copy = ServiceCatalog.parse(bundled.write())
        assertEquals(bundled.write(), copy.write())
        assertEquals(bundled.date, copy.date)
    }

    @Test fun aHostMatchesTheWayTheCoreMatchesIt() {
        val lists = catalog(mapOf(ServiceCategory.AI to listOf("+.tree.example", "only.example")))
        assertEquals("+.tree.example", lists.match(ServiceCategory.AI, "a.b.Tree.Example."))
        assertEquals("+.tree.example", lists.match(ServiceCategory.AI, "tree.example"))
        assertEquals("only.example", lists.match(ServiceCategory.AI, "only.example"))
        assertNull(lists.match(ServiceCategory.AI, "sub.only.example"))
        assertNull(lists.match(ServiceCategory.AI, "nottree.example"))
        assertEquals("192.0.2.0/24", lists.matchAddress(ServiceCategory.MESSAGING, "192.0.2.77"))
        assertEquals("2001:db8::/32", lists.matchAddress(ServiceCategory.MESSAGING, "2001:db8:1::5"))
        assertNull(lists.matchAddress(ServiceCategory.MESSAGING, "198.51.100.1"))
        assertNull(lists.matchAddress(ServiceCategory.AI, "192.0.2.77"))
    }

    @Test fun aListThatLostMostOfItsEntriesIsNotAnUpdate() {
        val before = catalog(mapOf(ServiceCategory.AI to List(10) { "a$it.example" }))
        catalog(mapOf(ServiceCategory.AI to List(5) { "a$it.example" }), before)
        assertThrows(RuleSetException::class.java) { catalog(mapOf(ServiceCategory.AI to List(4) { "a$it.example" }), before) }
        assertThrows(IllegalArgumentException::class.java) { ServiceCatalog.parse("something else") }
    }

    @Test fun rulesKeepTheCategoryOrderAndNeverResolveForAnAddress() {
        val lists = catalog(emptyMap())
        val rules = ServiceRuleCompiler.rules(mapOf(ServiceCategory.STREAMING to "B", ServiceCategory.AI to "A"), lists)
        assertEquals(listOf("RULE-SET,weave_svc_ai,A", "RULE-SET,weave_svc_streaming,B", "RULE-SET,weave_svc_streaming_ip,B,no-resolve"), rules)
        val providers = ServiceRuleCompiler.providers(listOf(ServiceCategory.AI), lists)
        assertTrue("weave_svc_ai:" in providers && "weave_svc_streaming" !in providers)
        assertEquals(ServiceCategory.STREAMING, ServiceRuleCompiler.category("weave_svc_streaming_ip"))
        assertNull(ServiceRuleCompiler.category("streaming"))
        assertNull(ServiceRuleCompiler.category("weave_svc_future"))
    }

    @Test fun onlyDifferentOutcomesAreConflicts() {
        val lists = catalog(mapOf(
            ServiceCategory.AI to listOf("+.shared.example", "ai.example"),
            ServiceCategory.STREAMING to listOf("+.shared.example", "+.video.example", "local.example"),
        ))
        val exits = mapOf(ServiceCategory.AI to first, ServiceCategory.STREAMING to second)
        val rule = LocalRouteRule(type = LocalRuleType.DOMAIN, value = "local.example", action = LocalRuleAction.DIRECT)
        val found = ServiceConflicts.find(exits, lists, listOf(rule))
        assertEquals(listOf(ServiceCategory.AI to "shared.example", null to "local.example"), found.map { it.winner to it.example })
        assertTrue(found.all { it.category == ServiceCategory.STREAMING && it.count == 1 })
        assertTrue(ServiceConflicts.find(exits, lists, listOf(rule.copy(enabled = false))).none { it.winner == null })
        // The label is only text for the user.
        assertTrue(ServiceConflicts.find(exits.mapValues { first.copy(label = it.key.id) }, lists, emptyList()).isEmpty())
        assertTrue(ServiceConflicts.find(mapOf(ServiceCategory.STREAMING to direct), lists, listOf(rule)).isEmpty())
    }
}
