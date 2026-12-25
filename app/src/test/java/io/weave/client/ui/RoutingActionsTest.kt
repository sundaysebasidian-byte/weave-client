package io.weave.client.ui

import io.weave.client.apps.AppInstall
import io.weave.client.apps.newInstalls
import io.weave.client.core.diagnostics.RuleUse
import io.weave.client.core.vpn.*
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.routing.*
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RoutingActionsTest {
    private val host = LocalRouteRule(type = LocalRuleType.DOMAIN, value = "api.example.org", action = LocalRuleAction.DIRECT)
    private val service = CustomService(UUID.randomUUID().toString(), "Work", ServiceCategory.DEVELOPMENT,
        listOf("api.example.org", "192.0.2.0/24", "2001:db8::/32"), RouteTarget(RouteKind.BLOCK, ""))

    @Test fun customServiceValidationAndConflictPriority() {
        assertEquals("api.example.org", service.match("cdn.api.example.org"))
        assertNull(service.match("notapi.example.org"))
        assertEquals("192.0.2.0/24", service.match("192.0.2.8"))
        assertEquals("2001:db8::/32", service.match("2001:db8::1"))
        assertEquals("IP-CIDR6,2001:db8::/32,REJECT,no-resolve", service.rules("REJECT").last())
        val catalog = ServiceCatalog.of("2026-12-25", ServiceCategory.entries.associateWith { listOf("+.example.org") },
            ServiceCategory.entries.associateWith { listOf("198.51.100.0/24") })
        val book = ServiceBook(mapOf(ServiceCategory.AI to RouteTarget(RouteKind.DIRECT, "")), listOf(service))
        assertEquals(ServiceCategory.AI, book.conflicts(catalog, emptyList()).single().builtin)
        assertNull(book.conflicts(catalog, listOf(host)).single().builtin)
        assertTrue(book.conflicts(catalog, listOf(host.copy(action = LocalRuleAction.REJECT))).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { service.copy(entries = listOf("example.org,DIRECT")) }
        assertThrows(IllegalArgumentException::class.java) { service.copy(entries = List(129) { "a$it.example.org" }) }
        assertThrows(IllegalArgumentException::class.java) {
            ServiceBook(custom = List(17) { service.copy(id = UUID.randomUUID().toString(), name = "A$it") })
        }
    }

    @Test fun connectionHostScopeAndOutletAreExplicit() {
        val options = expandedDestinations("api.cdn.example.org:443", "tcp") {
            assertEquals("api.cdn.example.org", it)
            "example.org"
        }
        assertEquals(listOf("example.org"), expandedDestinations("example.org", "tcp") { null }.map { it.value })
        assertEquals(listOf("api.cdn.example.org", "example.org", "api.cdn.example.org:443/tcp"), options.map { it.value })
        assertEquals(LocalRuleType.IP_CIDR6, expandedDestinations("[2001:db8::1]:443", "tcp").single().type)
        assertEquals(LocalRuleAction.DIRECT, observedExit(listOf("DIRECT"), emptyMap(), emptyList())?.action)
        val group = UUID.randomUUID().toString()
        assertEquals(group, observedExit(listOf("relay", "group.$group"), mapOf(group to "Work"), emptyList())?.group)
        assertNull(observedExit(listOf("unavailable"), emptyMap(), emptyList()))
        val target = RouteTarget(RouteKind.FIXED, "Work", "source", "relay")
        assertEquals(target, observedExit(listOf("node.source.relay"), emptyMap(), listOf(target))?.pinned)
        val rule = AppDomainRule("org.example.app", "api.example.org", DestinationAction.DIRECT, type = LocalRuleType.DOMAIN)
        assertEquals("AND,((UID,10123),(DOMAIN,api.example.org)),DIRECT", rule.compile(10123, emptySet()))
    }

    @Test fun wallAndMonotonicTimeCanOnlyShortenAndRebootExpires() {
        val zone = ZoneId.of("America/Los_Angeles")
        val wall = ZonedDateTime.parse("2026-11-01T00:00:00-07:00[America/Los_Angeles]").toInstant().toEpochMilli()
        val start = RuleClock(wall, 100, 12)
        assertEquals(25 * 3_600_000L, start.deadline(RuleClock.END_OF_DAY, zone) - wall)
        assertEquals(3_600_000L, start.deadline(60) - wall)
        val row = AppDomainRule("", "example.org", DestinationAction.REJECT, until = start.deadline(15), created = start)
        assertEquals("DOMAIN-SUFFIX,example.org,REJECT", row.compile(0, emptySet()))
        assertEquals(900_000L, row.remaining(start))
        assertEquals(0L, row.remaining(start.copy(wall = wall - 1)))
        assertEquals(0L, row.remaining(start.copy(elapsed = 900_100L)))
        assertEquals(0L, row.remaining(start.copy(wall = wall + 900_000)))
        assertEquals(0L, row.remaining(start.copy(boot = 13)))
        assertTrue(NetworkProfiles(appRules = listOf(row)).resolve(LinkClass.WIFI, wall, 2, start.copy(boot = 13)).rules.isEmpty())
    }

    @Test fun expiredOverlayRevealsPermanentRuleWithoutReplacingIt() {
        val start = RuleClock(10_000, 100, 1)
        val permanent = AppDomainRule("org.example.app", "example.org", DestinationAction.REJECT)
        val timer = permanent.copy(action = DestinationAction.DIRECT, created = start, until = start.deadline(15))
        val profile = NetworkProfiles(appRules = listOf(permanent, timer))
        assertEquals(listOf(timer), profile.resolve(LinkClass.WIFI, start.wall, 10, start).rules)
        assertEquals(listOf(permanent), profile.resolve(LinkClass.WIFI, timer.until, 10).rules)
        assertThrows(IllegalArgumentException::class.java) { NetworkProfiles(appRules = listOf(timer, timer)) }
    }

    @Test fun exchangeDoesNotExposeProxiesAndRequiresRemapping() {
        val group = UUID.randomUUID().toString()
        val grouped = host.copy(id = UUID.randomUUID().toString(), groupId = group, action = LocalRuleAction.REJECT, enabled = false)
        val exported = exportLocalRules(listOf(host, grouped))
        assertFalse(group in exported)
        assertFalse(host.id in exported)
        val read = parseLocalExchange(exported)
        assertEquals(setOf(1), read.unknown)
        assertFalse(read.rows.last().enabled)
        assertEquals(host, read.rows.first().copy(id = host.id))
        assertEquals(setOf(0, 1), parseLocalExchange(exported.replace("DIRECT", "OTHER")).unknown)
        assertEquals(listOf(1), parseLocalExchange(exported.replace("/1", "/2")).invalid)
        assertEquals(listOf(2), parseLocalExchange("$RULE_HEADER\nDOMAIN\tinvalid host\tDIRECT\t1").invalid)
    }

    @Test fun plainDomainsDeduplicateAndKeepOriginalLineNumbers() {
        val input = "API.example.org.\n\n bad line\nwww.example.org\nwww.example.org\nexample.org#junk"
        val batch = parseRuleBatch(input, listOf(host), RulePage.DOMAINS, RuleExit(LocalRuleAction.DIRECT))
        assertEquals(listOf(3, 6), batch.invalid)
        assertEquals(2, batch.duplicates)
        assertEquals("www.example.org", batch.rows.single().value)
    }

    @Test fun unusedSuggestionNeedsFreshEvidenceAndInstalledIdentity() {
        val row = RuleUse(7, "Domain · api.example.org", "DIRECT", 0, 0, true)
        val stats = InstalledRuleStats(100, 7, listOf(host.id), LocalRuleCompiler.revision(listOf(host)))
        val now = 3_600_100L
        assertEquals(host, unusedRule(row, stats, now, listOf(host)))
        assertNull(unusedRule(row, stats, now - 1, listOf(host)))
        assertNull(unusedRule(row.copy(index = 8), stats, now, listOf(host)))
        assertNull(unusedRule(row.copy(hits = 1), stats, now, listOf(host)))
        assertNull(unusedRule(row.copy(checked = false), stats, now, listOf(host)))
        assertNull(unusedRule(row, stats, now, listOf(host.copy(enabled = false))))
        assertNull(unusedRule(row, stats, now, listOf(host.copy(value = "other.example.org"))))
    }

    @Test fun installationWatermarkExcludesUpdatesClonesSystemAndExistingRules() {
        val row = AppInstall("org.example.one", 120, system = false, currentUser = true)
        val rows = listOf(row, row, row.copy(name = "system", system = true), row.copy(name = "update", installed = 100),
            row.copy(name = "clone", currentUser = false), row.copy(name = "two"))
        assertEquals(listOf(row), newInstalls(rows, 100, 120, setOf("two")))
        assertTrue(newInstalls(rows, 120, 130, emptySet()).isEmpty())
    }

    @Test fun pauseRequiresKnownUnmanagedVpn() {
        assertTrue(allowPortalPause(true, false, false, false))
        assertFalse(allowPortalPause(true, false, false, null))
        assertFalse(allowPortalPause(true, false, true, false))
        assertFalse(allowPortalPause(true, false, false, true))
        assertFalse(allowPortalPause(true, true, false, false))
        assertFalse(allowPortalPause(false, false, false, false))
    }

    @Test fun recoveryClosesOnlyPendingEventOnceAndPreservesLegacyUnknown() {
        val old = GuardEvent(Interruption.NETWORK, 1)
        val base = GuardSession(boot = 7, last = old)
        assertEquals(base, base.recovered(RecoveryMethod.MANUAL, 8, 100, 7))
        val lost = GuardEvent(Interruption.NETWORK, 70_000, pending = true, elapsed = 300)
        val restored = base.noted(lost).recovered(RecoveryMethod.NETWORK, 69_000, 900, 7)
        assertEquals(600L, restored.last?.duration)
        assertEquals(RecoveryMethod.NETWORK, restored.last?.method)
        assertEquals(restored, restored.recovered(RecoveryMethod.MANUAL, 75_000, 1_000, 7))
        assertNull(base.noted(lost).recovered(RecoveryMethod.AUTOMATIC, 76_000, 50, 8).last?.duration)
    }
}
