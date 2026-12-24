package io.weave.client.core.diagnostics

import io.weave.client.core.engine.MihomoTunDefaults
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.appliedTunIpMode
import io.weave.client.data.GrantDisplayName
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.ui.grantDraftLimits
import org.junit.Assert.*
import org.junit.Test

class LocalNetworkEvidenceTest {
    @Test fun labelIsOptionalBoundedAndRejectsHiddenOverrides() {
        assertEquals("平板 👩‍💻", GrantDisplayName.normalize(" 平板 👩‍💻 "))
        assertEquals("", GrantDisplayName.normalize("   "))
        assertTrue(GrantDisplayName.accepts("😀".repeat(48)))
        for (bad in listOf("😀".repeat(49), "abc\u202e", "x\u0000", "x\n", "\ud800")) {
            assertFalse(GrantDisplayName.accepts(bad))
        }
    }

    @Test fun rateAndLifetimeKeepExistingBounds() {
        assertEquals(60_000, grantDraftLimits("1", "1")?.durationMs?.toInt())
        assertEquals(20 * 1024 * 1024, grantDraftLimits("10080", "20480")?.bytesPerSec)
        for ((time, rate) in listOf("" to "1", "10081" to "1", "15" to "0", "1" to "20481", "1" to "1.1")) {
            assertNull(grantDraftLimits(time, rate))
        }
    }

    @Test fun lifetimesReadAsTheLargestWholeUnit() {
        assertEquals(listOf("15 min", "90 min", "1 h", "8 h", "1 d", "7 d"),
            listOf(15, 90, 60, 480, 1_440, 10_080).map { io.weave.client.ui.grantDuration(it) })
    }

    @Test fun malformedAndSaturatedActiveByteCountersAreIncomplete() {
        for (bad in listOf(null, -1, "100", 2.5, 1e40)) {
            val counter = ActiveShareByteCounter()
            counter.include(0)
            counter.include(23L)
            assertTrue(counter.complete)
            counter.include(bad)
            counter.include(7)
            assertEquals(30L, counter.bytes)
            assertFalse(counter.complete)
        }
        val overflow = ActiveShareByteCounter()
        overflow.include(Long.MAX_VALUE)
        overflow.include(0)
        assertTrue(overflow.complete)
        overflow.include(1L)
        assertEquals(Long.MAX_VALUE, overflow.bytes)
        assertFalse(overflow.complete)
    }

    @Test fun installedModeNeverComesFromSavedSettingOrUnreadyPath() {
        try {
            VpnRuntimeState.update(ConnectionState.CONNECTING)
            VpnRuntimeState.reportInstalledTunIpMode(Ipv6Mode.IPV6_ONLY)
            assertNull(VpnRuntimeState.snapshot.value.appliedTunIpMode())
            VpnRuntimeState.update(ConnectionState.CONNECTED)
            assertNull(VpnRuntimeState.snapshot.value.appliedTunIpMode())
            VpnRuntimeState.reportInstalledTunIpMode(Ipv6Mode.IPV4_ONLY)
            assertEquals(Ipv6Mode.IPV4_ONLY, VpnRuntimeState.snapshot.value.appliedTunIpMode())
            VpnRuntimeState.pathChanged(NetworkPathStatus.WAITING_NETWORK)
            assertNull(VpnRuntimeState.snapshot.value.appliedTunIpMode())
            VpnRuntimeState.update(ConnectionState.CONNECTING)
            VpnRuntimeState.update(ConnectionState.CONNECTED)
            assertNull(VpnRuntimeState.snapshot.value.appliedTunIpMode())
        } finally {
            VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        }
    }

    @Test fun malformedStoredModeRecoversBothFamiliesAndKeepsNativeMtu() {
        for (value in listOf(null, "", "IPV5", "dual_stack")) {
            val mode = Ipv6Mode.fromStoredName(value)
            assertEquals(Ipv6Mode.DUAL_STACK, mode)
            assertEquals(listOf("0.0.0.0", "::"), MihomoTunDefaults.addresses(mode).map { it.defaultRoute })
        }
        assertEquals(Ipv6Mode.IPV6_ONLY, Ipv6Mode.fromStoredName("IPV6_ONLY"))
        assertEquals(9000, MihomoTunDefaults.MTU)
    }

    @Test fun acceptsOnlyBoundedRevisionReportsAndDistinguishesMismatches() {
        val pin = "e26714a181ac0e2fa803453c0a8e9a9ce94e31cb"
        assertEquals("e26714a", parseMihomoRevision(true, "E26714A"))
        assertEquals(pin, parseMihomoRevision(true, pin))
        assertNull(parseMihomoRevision("true", "e26714a"))
        for (bad in listOf("1.18.0", "zzzzzzz", " e26714a", "e26714a\n", "e26714a" + "b".repeat(34), 1234567)) {
            assertNull(parseMihomoRevision(true, bad))
        }
        assertTrue(matchesBundledCoreStamp(pin, "e26714a"))
        assertTrue(matchesBundledCoreStamp(pin, pin))
        assertFalse(matchesBundledCoreStamp(pin, "e26714b"))
        assertFalse(matchesBundledCoreStamp(pin, "e26714a" + "f".repeat(33)))
    }
}
