package io.weave.client.ui

import io.weave.client.core.diagnostics.*
import io.weave.client.core.ipc.automationTarget
import io.weave.client.core.ipc.controlId
import io.weave.client.core.share.GuideAccess
import io.weave.client.core.share.ShareGuide
import io.weave.client.core.vpn.ownsPause
import io.weave.client.core.vpn.restoredDeadline
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.lockDue
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.RuleClock
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class AutomationDiagnosticsTest {
    private val node = ProxyNode("n1", "Fixture", "", "1234abcd-1", "socks5", null)
    private val row = CoreConnection("a", 10123, "", "tcp", "example.com", "Match", emptyList(),
        10, 20, "2026-01-01T01:02:00Z", true, "weave:1234abcd:Fixture")

    @Test fun timerUsesSameBootElapsedTimeEvenAfterWallClockChanges() {
        val clock = RuleClock(100, 90_000, 4)
        assertEquals(90001L, restoredDeadline(90001, 4, clock))
        assertEquals(1000L, restoredDeadline(1000, 4, clock.copy(wall = 99_999_999)))
        assertEquals(0L, restoredDeadline(90001, 3, clock))
        assertEquals(0L, restoredDeadline(90001, -1, clock.copy(boot = -1)))
        assertEquals(0L, restoredDeadline(Long.MAX_VALUE, 4, clock))
    }

    @Test fun userStopRevocationOrNewGenerationRetiresWifiResume() {
        assertTrue(ownsPause(true, false, 3, 3))
        assertFalse(ownsPause(false, false, 3, 3))
        assertFalse(ownsPause(true, true, 3, 3))
        assertFalse(ownsPause(true, false, 3, 4))
    }

    @Test fun lockHasNoSavedUnlockAndEnforcesExactTimeout() {
        assertFalse(lockDue(-1, null, 0))
        assertTrue(lockDue(0, 5, 5))
        assertTrue(lockDue(15, null, 100))
        assertFalse(lockDue(1, 10, 60009))
        assertTrue(lockDue(1, 10, 60010))
        assertTrue(lockDue(1, 10, 9))
    }

    @Test fun automationAcceptsOnlyOneExistingFullyQualifiedTarget() {
        val groups = listOf(CustomProxyGroup("group-id", "Fixture", members = emptyList()))
        fun find(id: String) = automationTarget(id, listOf(node), groups)
        assertEquals(RouteKind.GROUP, find("group.group-id")?.kind)
        assertEquals(RouteKind.FIXED, find(node.controlId())?.kind)
        for (invalid in listOf("DIRECT", "Fixture", "group.", "node.n1", "group.group-id\n", "node.1234abcd-1.n2")) {
            assertNull(find(invalid))
        }
        assertNull(automationTarget(node.controlId(), listOf(node, node), groups))
    }

    @Test fun shortcutsHaveOpaqueIdsAndFollowRenamesAndRemoval() {
        val id = "wv-" + UUID.nameUUIDFromBytes(node.controlId().encodeToByteArray())
        fun entries(nodes: List<ProxyNode>, slots: Int = 2) =
            launcherEntries(id, launcherFavorites(nodes, setOf("1234abcd-1/n1"), setOf(node.subscriptionId)), slots)
        assertEquals(listOf(id, "wv-profiles"), entries(listOf(node)).map { it.id })
        assertEquals("New", entries(listOf(node.copy(alias = "New")), 1).single().node?.displayName)
        assertTrue(entries(emptyList()).isEmpty())
        assertTrue(entries(listOf(node.copy(hidden = true))).isEmpty())
        assertTrue(entries(listOf(node), 0).isEmpty())
    }

    @Test fun speedsHandleReuseGapsAndCounterResetsAndGroupByOwner() {
        val history = ConnectionSpeeds()
        assertNull(history.sample(listOf(row), 10).single().bytesPerSecond)
        val next = row.copy(uploadBytes = 100, downloadBytes = 130)
        assertEquals(100L, history.sample(listOf(next), 2010).single().bytesPerSecond)
        assertNull(history.sample(listOf(row), 3010).single().bytesPerSecond)
        assertNull(history.sample(listOf(next), 10000).single().bytesPerSecond)
        assertNull(history.sample(listOf(next.copy(uid = 10)), 11000).single().bytesPerSecond)
        val rows = listOf(row.copy(bytesPerSecond = 8), row.copy(id = "b", bytesPerSecond = 6),
            row.copy(id = "c", uid = 5, bytesPerSecond = 10), row.copy(id = "d", uid = -1))
        val labels = mapOf(5 to ConnectionLabel("Beta", Instant.EPOCH), 10123 to ConnectionLabel("Alpha", Instant.EPOCH))
        assertEquals("c", SocketOptions(SocketOrder.SPEED).project(rows, "", labels) {}.first().id)
        assertEquals("a", SocketOptions(SocketOrder.APP).project(rows.reversed(), "", labels) {}[1].id)
        assertEquals(14L, groupSockets(rows, labels, SocketOrder.SPEED) {}.first().speed)
    }

    @Test fun appCloseExcludesReusedUidOtherAppsAndUnknownStarts() {
        val install = ConnectionLabel("Fixture", Instant.parse("2026-01-01T01:01:00Z"))
        val rows = listOf(row, row.copy(id = "other", uid = 999), row.copy(id = "old", startedAt = "2024-01-01T00:00:00Z"),
            row.copy(id = "unknown", startedAt = ""), row.copy(id = "second", destination = "192.0.2.1"))
        assertEquals(listOf("a", "second"), ownedConnectionIds(rows, row.uid, install))
        assertTrue(ownedConnectionIds(rows, row.uid, install.copy(installedAt = null)).isEmpty())
        assertTrue(ownedConnectionIds(rows, row.uid, install.copy(text = "")).isEmpty())
    }

    @Test fun nodeHistoryNeedsUniqueTerminalAndDoesNotInflateTotalsOrBackfill() {
        val index = TrafficNodes(listOf(node))
        val key = requireNotNull(index.key(row))
        assertEquals("Fixture", index.label(key))
        assertNull(index.key(row.copy(observedTerminal = "DIRECT")))
        assertNull(TrafficNodes(listOf(node, node.copy(id = "n2"))).key(row))
        val counter = TrafficCounter()
        val start = ObservedCounter("a", "start", EvidenceRoute.PROXY, EvidenceRule.MATCH, 10, 20, key)
        assertTrue(counter.sample(listOf(start), 10).isEmpty())
        val deltas = counter.sample(listOf(start.copy(up = 13)), 2010)
        val token = UUID.randomUUID()
        val history = TrafficHistory(TrafficConsent(token, 1, true), deltas.map { TrafficDay(30, it.key, it.value) })
        val encoded = requireNotNull(TrafficHistoryCodec.encode(history))
        assertFalse("Fixture" in encoded)
        assertEquals(history, TrafficHistoryCodec.decode(encoded))
        assertEquals(3L, history.totals()[30]?.up)
        assertEquals(3L, prepareTrafficEvidence(history, 30, 1).nodes.single().count.up)
        assertTrue(TrafficHistoryCodec.retain(history, 31).days.isEmpty())
        val legacy = TrafficHistoryCodec.decode("$token|7\n30|ROUTE|PROXY|7|9|2\n")
        assertFalse(requireNotNull(legacy.consent).nodes)
        assertTrue(prepareTrafficEvidence(legacy, 30, 7).nodes.isEmpty())
    }

    @Test fun csvProtectsSpreadsheetCellsAndPreservesUnicode() {
        for (prefix in listOf("=", "+", "-", "@", "  =", "\t@", "\uFEFF+")) {
            assertTrue(csvField(prefix + "1").startsWith("\"'"))
        }
        assertEquals("\"节点,\"\"A\"\" \"", csvField("节点,\"A\"\n"))
        val bytes = trafficCsv(listOf(TrafficDay(0, TrafficKey(EvidenceAxis.NODE, "key"), TrafficCount(2,3)))) { "=节点" }
        assertTrue(bytes.startsWith("\uFEFFdate,"))
        assertTrue(bytes.endsWith("1970-01-01,NODE,\"'=节点\",2,3,0\r\n"))
    }

    @Test fun exportHasNoRawTokensEvenWithUnknownLevels() {
        val secret = "alice@example.com /data/user/0/file 192.0.2.2 [2001:db8::1] Fixture"
        assertEquals("[warning] timeout\n[unknown] other\n",
            diagnosticLog(listOf(CoreLogLine("warning", "timeout $secret"), CoreLogLine(secret, secret))))
    }

    @Test fun harmonyTakesPriorityOverAndroidAndIncludesPac() {
        val access = GuideAccess("test-user", "fictional", 7890)
        val key = ShareGuide.key(access.user, access.password)
        val html = ShareGuide.answer("/$key/", "192.0.2.1", null, "Android HarmonyOS", listOf(access)) { it.name }
            .body.decodeToString()
        assertTrue(html.contains("<details open><summary>HarmonyOS</summary><p>HARMONY</p>"))
        assertTrue(html.substringAfter("HarmonyOS").substringBefore("</details>").contains("/$key/proxy.pac"))
    }
}
