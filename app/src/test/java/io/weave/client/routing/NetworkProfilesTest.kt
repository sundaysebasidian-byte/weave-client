package io.weave.client.routing

import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.StrategyScope
import org.junit.Assert.*
import org.junit.Test

class NetworkProfilesTest {
    private val wifi = NetworkScene(AutomaticStrategy.FAILOVER, null, StrategyScope.PER_SUBSCRIPTION, true, 180)
    private val base = AppDomainRule("sample.example", "", DestinationAction.REJECT)
    private val special = base.copy(domain = "example.org", action = DestinationAction.DIRECT, link = LinkClass.WIFI, until = 42)

    @Test fun exceptionsHaveNetworkScopeAndExpireOnTheBoundary() {
        val config = NetworkProfiles(mapOf(LinkClass.WIFI to wifi), listOf(base, special), quietHours = true)
        val current = config.resolve(LinkClass.WIFI, 41, 22)
        assertEquals(listOf(special, base), current.rules)
        assertEquals(180, current.interval)
        assertEquals(900, config.resolve(LinkClass.WIFI, 42, 23).interval)
        assertEquals(180, config.resolve(LinkClass.WIFI, 42, 7).interval)
        assertEquals(listOf(base), config.resolve(LinkClass.WIFI, 42, 7).rules)
        assertEquals(listOf(base), config.resolve(LinkClass.CELLULAR, 41, 7).rules)
        assertEquals(wifi, config.resolve(LinkClass.TRUSTED, 41, 7).scene)
        assertEquals("AND,((UID,1234),(DOMAIN-SUFFIX,example.org)),DIRECT", special.compile(1234, emptySet()))
    }

    @Test fun staleGroupNeverBecomesDirect() {
        val id = java.util.UUID.randomUUID().toString()
        val rule = base.copy(action = DestinationAction.GROUP, group = id)
        assertEquals("UID,20,REJECT", rule.compile(20, emptySet()))
        assertEquals("UID,20,group.$id", rule.compile(20, setOf(id)))
    }

    @Test fun untrustedSelectorsAndDuplicateOverridesCannotBeSaved() {
        for (bad in listOf("a.com,REJECT", "foo\nbar", "127.0.0.1", ".a.org")) {
            assertThrows(IllegalArgumentException::class.java) { special.copy(domain = bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { NetworkProfiles(appRules = listOf(base, base)) }
        assertThrows(IllegalArgumentException::class.java) { NetworkProfiles(sampleMiB = 32) }
        listOf("http://example.org/test", "https://localhost/a", "https://host.example/t?key=test",
            "https://host.example/x#token", "https://10.0.0.1/test").forEach {
            assertTrue(runCatching { NetworkProfiles(healthUrl = it) }.isFailure)
        }
    }
}
