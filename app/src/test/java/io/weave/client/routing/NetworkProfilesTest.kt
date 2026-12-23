package io.weave.client.routing

import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.NetworkPreferences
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

    @Test fun specificWifiRuleOverridesWifiUntilItExpiresThenFallsBack() {
        val wifiRule = base.copy(link = LinkClass.WIFI, action = DestinationAction.DEFAULT)
        val metered = base.copy(link = LinkClass.METERED, until = 42)
        val config = NetworkProfiles(appRules = listOf(base, wifiRule, metered, special))
        assertEquals(listOf(special, metered), config.resolve(LinkClass.METERED, 41, 9).rules)
        assertEquals(listOf(wifiRule), config.resolve(LinkClass.METERED, 42, 9).rules)
        assertEquals(listOf(special, wifiRule), config.resolve(LinkClass.TRUSTED, 41, 9).rules)
        assertEquals(listOf(base), config.resolve(LinkClass.CELLULAR, 41, 9).rules)
    }

    @Test fun scheduledProbeBoundariesCoverDaytimeAndCrossMidnight() {
        val day = NetworkProfiles(quietHours = true, quietStart = 8, quietEnd = 16)
        val start = java.time.ZonedDateTime.parse("2027-01-01T08:00:00Z")
        assertEquals(start.plusHours(8).toInstant().toEpochMilli(), day.nextBoundary(start))
        assertEquals(900, day.resolve(LinkClass.WIFI, 0, 8).interval)
        assertEquals(0, day.resolve(LinkClass.WIFI, 0, 16).interval)
        val night = day.copy(quietStart = 22, quietEnd = 6)
        assertEquals(start.plusHours(22).toInstant().toEpochMilli(), night.nextBoundary(start.plusHours(15)))
        assertEquals(900, night.resolve(LinkClass.WIFI, 0, 2).interval)
        assertThrows(IllegalArgumentException::class.java) { day.copy(quietEnd = 8) }
    }

    @Test fun probeEditorAndStoredProfileHaveTheSameBoundary() {
        val limit = "https://example.org/".padEnd(256, 'x')
        for (valid in listOf("", limit, "https://example.org/", "https://a-1.example.org/health_check")) {
            assertTrue(NetworkProfiles.validHealthUrl(valid))
            assertEquals(valid, NetworkProfiles(healthUrl = valid).healthUrl)
        }
        for (invalid in listOf(limit + "x", "https://example.org", "https://x.local/a", "https://host.1/a",
            "https://a..example.org/", "https://user:pass@example.org/", "https://example.org/a?b")) {
            assertFalse(NetworkProfiles.validHealthUrl(invalid))
            assertThrows(IllegalArgumentException::class.java) { NetworkProfiles(healthUrl = invalid) }
        }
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

    @Test fun aDomainMayHaveItsOwnEncryptedServersOnly() {
        val servers = "https://dns.example/dns-query\ntls://dns.example.org"
        val own = DnsOverride("corp.example", DnsProfile.CUSTOM, false, servers)
        assertEquals(servers.lines(), own.nameServers(NetworkPreferences(customDnsEndpoint = "https://other.example/dns-query")))
        assertEquals(servers, DnsOverride.normalizedServers(" $servers \n"))
        for (bad in listOf("", "192.0.2.1", "udp://192.0.2.1", "https://user:pw@dns.example/dns-query")) assertNull(bad, DnsOverride.normalizedServers(bad))
        for (bad in listOf<() -> Unit>({ DnsOverride("corp.example", DnsProfile.CUSTOM, false) },
            { DnsOverride("corp.example", DnsProfile.GOOGLE_DNS, false, servers) }, { DnsOverride("corp.example", DnsProfile.CUSTOM, false, "192.0.2.1") }))
            assertThrows(IllegalArgumentException::class.java) { bad() }
    }
}
