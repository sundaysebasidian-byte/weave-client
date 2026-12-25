package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreLogLine
import io.weave.client.core.diagnostics.coreLogReceiptTime
import io.weave.client.core.diagnostics.coreLogTime
import io.weave.client.core.diagnostics.diagnosticLog
import io.weave.client.core.vpn.*
import io.weave.client.domain.ConnectionState
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

class SessionDiagnosticsTest {
    private val home = TrustedWifiId("Fixture", "02:00:00:00:00:42", 2)
    private val other = home.copy(bssid = "02:00:00:00:00:43")
    private val link = TrustedWifiLink(home, 1L, listOf("192.0.2.10"))

    @Test fun manualOverrideEndsAtDepartureEvenOnReturnToTheSameAccessPoint() {
        val manual = ManualWifiSession()
        manual.connect(1L, home)
        manual.policy(home)
        manual.observed(2L, null)
        manual.observed(1L, home)
        assertTrue(manual.keepsVpn(link.copy(addresses = listOf("192.0.2.11"))))
        assertFalse(manual.keepsVpn(link.copy(networkHandle = 2L)))
        manual.observed(1L, null)
        manual.observed(1L, home)
        assertFalse(manual.keepsVpn(link))

        manual.connect(1L, home)
        manual.observed(1L, other)
        manual.observed(1L, home)
        assertFalse(manual.keepsVpn(link))
    }

    @Test fun delayedIdentityCanOnlyCompleteTheManualNetworkAndPolicy() {
        val manual = ManualWifiSession()
        manual.connect(1L, null)
        manual.policy(home)
        assertFalse(manual.keepsVpn(link.copy(id = other)))
        manual.observed(1L, home)
        assertTrue(manual.keepsVpn(link))
        manual.policy(null)
        manual.policy(home)
        assertFalse(manual.keepsVpn(link))
        manual.connect(1L, other)
        manual.policy(home)
        assertFalse(manual.keepsVpn(link))
        manual.connect(null, null)
        manual.observed(1L, home)
        assertFalse(manual.keepsVpn(link))
    }

    @Test fun firstEnableStopAndRecreationDoNotInheritManualPriority() {
        val manual = ManualWifiSession()
        manual.connect(1L, null)
        manual.policy(null)
        manual.policy(home)
        assertFalse(manual.keepsVpn(link))
        manual.connect(1L, home)
        assertTrue(manual.keepsVpn(link))
        assertFalse(ManualWifiSession().keepsVpn(link))
        manual.reset()
        assertFalse(manual.keepsVpn(link))
        assertTrue(isManualConnect(WeaveVpnService.ACTION_START, managed = false, recovering = false))
        assertFalse(isManualConnect(WeaveVpnService.ACTION_START, managed = true, recovering = false))
        assertFalse(isManualConnect(WeaveVpnService.ACTION_START, managed = false, recovering = true))
        for (action in listOf(null, WeaveVpnService.ACTION_RELOAD, WeaveVpnService.ACTION_RELOAD_IF_RUNNING,
            "io.weave.client.action.RECOVER_PROCESS", "io.weave.client.action.RESUME_AFTER_BOOT",
            "io.weave.client.action.RESUME_AFTER_UPDATE", "android.net.VpnService")) {
            assertFalse(isManualConnect(action, managed = false, recovering = false))
        }
    }

    @Test fun pausedShortcutsConnectWithoutOverridingSystemOwnership() {
        val paused = VpnRuntimeSnapshot(ConnectionState.CONNECTING, trustedPause = true)
        assertEquals(VpnShortcutAction.CONNECT, VpnShortcutAction.forSession(paused, false))
        assertEquals(VpnShortcutAction.SYSTEM_SETTINGS, VpnShortcutAction.forSession(paused, true))
        assertEquals(VpnShortcutAction.DISCONNECT, VpnShortcutAction.forSession(paused.copy(trustedPause = false), false))
    }

    @Test fun logFieldsUseDestinationPortAndTerminalNotProcessRuleOrSelector() {
        val source = "192.0.2.1:12345(com.example.reader, uid=10123)"
        val target = "timeout.example.com:443"
        val node = "weave:1234abcd:Fixture [12]"
        val result = diagnosticLog(listOf(
            CoreLogLine("info", "[TCP] $source --> $target match DomainSuffix(example.com) using DEFAULT[$node]", coreLogTime("09:01:02")),
            CoreLogLine("info", "[UDP] [2001:db8::1]:123 --> [2001:db8::2]:53 match Match using WEAVE-DIRECT"),
            CoreLogLine("info", "[TCP] $source --> $target using policy[REJECT-DROP]"),
            CoreLogLine("info", "[TCP] $source --> $target doesn't match any rule using chain:fixture:$node"),
            CoreLogLine("warning", "[UDP] dial REJECT (match IPCIDR/192.0.2.0/24) $source --> [2001:db8::2]:53 error: i/o timeout"),
            CoreLogLine("warning", "[TCP] dial DIRECT $source --> $target error: connection refused by example.com:5555"),
        ))
        assertEquals(
            "09:01:02 [info] tcp port=443 rule=DomainSuffix route=proxy\n" +
                "[info] udp port=53 rule=Match route=direct\n" +
                "[info] tcp port=443 route=reject\n" +
                "[info] tcp port=443 route=proxy\n" +
                "[warning] udp port=53 rule=IPCIDR route=reject timeout\n" +
                "[warning] tcp port=443 route=direct refused\n",
            result,
        )
    }

    @Test fun fabricatedLogFieldsCannotInjectTextOrSubstitutePorts() {
        val start = "[TCP] 192.0.2.1:2345 --> "
        val result = diagnosticLog(listOf(
            CoreLogLine("info]\nforged", start + "alice@example.com:443 match Secret(/home/alice) using MyNode"),
            CoreLogLine("warning", start + "example.com:65536 match DstPort(12345) using GLOBAL"),
            CoreLogLine("debug", start + "example.com:443\n[info] forged:1234 using DIRECT"),
            CoreLogLine("info", start + "example.com:8080 match Domain(a --> b:9090) using DIRECT"),
            CoreLogLine("error", "[UDP] dial DIRECT Fixture 192.0.2.1:9000 --> example.com:0 error: certificate /private/fixture"),
            CoreLogLine("warning", "[TCP] fake --> example.com:8080 using DIRECT"),
            CoreLogLine("info", start + "example.com:443 match DomainSuffixBad(example.com) using \u202eFixture"),
            CoreLogLine("error", "[unknown] alice /private/fixture 192.0.2.1:12000"),
        ))
        assertEquals(
            "[unknown] tcp\n[warning] tcp rule=DstPort\n[debug] tcp\n[info] tcp\n" +
                "[error] udp certificate\n[warning] tcp\n[info] tcp port=443\n[error]\n",
            result,
        )
    }

    @Test fun logTimesUseThePhoneClockAtReceiptAcrossLocalMidnight() {
        val zone = ZoneId.of("Asia/Kathmandu")
        val before = Clock.fixed(Instant.parse("2026-01-01T18:14:59.999Z"), zone)
        val after = Clock.fixed(Instant.parse("2026-01-01T18:15:00.001Z"), zone)
        val lines = listOf(
            CoreLogLine("info", "Fixture", coreLogReceiptTime("18:14:59", before)),
            CoreLogLine("info", "Fixture", coreLogReceiptTime("18:14:59", after)),
            CoreLogLine("info", "Fixture", coreLogReceiptTime("", after)),
            CoreLogLine("info", "Fixture", coreLogReceiptTime("24:00:00", after)),
        )
        assertEquals("23:59:59 [info]\n00:00:00 [info]\n[info]\n[info]\n", diagnosticLog(lines))
    }

    @Test fun logTimesFollowBothDaylightSavingTransitionsAtReceipt() {
        val zone = ZoneId.of("America/Los_Angeles")
        fun local(utc: String) = coreLogReceiptTime(utc.substring(11, 19), Clock.fixed(Instant.parse(utc), zone))
        assertEquals(LocalTime.of(9, 19), local("2026-01-01T17:19:00Z"))
        assertEquals(LocalTime.of(1, 59, 59), local("2026-03-08T09:59:59Z"))
        assertEquals(LocalTime.of(3, 0), local("2026-03-08T10:00:00Z"))
        assertEquals(LocalTime.of(1, 59, 59), local("2026-11-01T08:59:59Z"))
        assertEquals(LocalTime.of(1, 0), local("2026-11-01T09:00:00Z"))
    }

    @Test fun timestampIsStrictAndDoesNotBreakLogFolding() {
        assertEquals(LocalTime.of(23, 59, 59), coreLogTime("23:59:59"))
        for (value in listOf("24:01:00", "02:00:01Z", "fixture", "00:00:00\nforged", "")) {
            assertNull(coreLogTime(value))
        }
        val first = CoreLogLine("info", "Fixture", coreLogTime("12:00:00"))
        val rows = listOf(VisibleLogLine(1, first), VisibleLogLine(2, first.copy(time = coreLogTime("12:00:01"))))
        assertEquals(mapOf(1L to 2, 2L to 0), LogView(fold = true).repetitions(rows))
    }
}
