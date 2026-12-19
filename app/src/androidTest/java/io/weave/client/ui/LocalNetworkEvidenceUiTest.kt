package io.weave.client.ui

import android.os.Bundle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.diagnostics.PrivacyConfiguration
import io.weave.client.core.ipc.CoreIpc
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.NetworkPreferences
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RoutingMode
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LocalNetworkEvidenceUiTest {
    @get:Rule val compose = createComposeRule()

    private val live = VpnRuntimeSnapshot(
        state = ConnectionState.CONNECTED,
        revision = 41,
        pathStatus = NetworkPathStatus.TUN_READY,
        installedTunIpMode = Ipv6Mode.IPV4_ONLY,
    )

    @Test fun installedEvidenceIsRedactedAndRejectsPartialPayloads() {
        val config = PrivacyConfiguration.from(
            RoutingMode.RULE, NetworkPreferences(
                dnsProfile = DnsProfile.CUSTOM, customDnsEndpoint = "tls://fixture.invalid",
                ipv6Mode = Ipv6Mode.IPV4_ONLY, blockUdpStun = true,
            ), emptyList(), null,
        )
        val encoded = CoreIpc.encodeState(live.copy(installedPrivacy = config), null)
        assertEquals(config, CoreIpc.decodeState(encoded).installedPrivacy)
        val evidence = requireNotNull(encoded.getBundle("installed_privacy"))
        assertEquals(setOf("dns", "transport", "bootstrap", "direct", "stun"), evidence.keySet())
        assertEquals("DOT", evidence.getString("transport"))
        assertFalse(evidence.toString().contains("fixture.invalid"))
        for (key in evidence.keySet()) {
            val partial = Bundle(encoded).apply {
                putBundle("installed_privacy", Bundle(evidence).apply { remove(key) })
            }
            assertNull(CoreIpc.decodeState(partial).installedPrivacy)
        }
        for (key in listOf("state", "tun_ip_mode", "installed_privacy")) {
            assertNull(CoreIpc.decodeState(Bundle(encoded).apply { remove(key) }).installedPrivacy)
        }
        evidence.putInt("stun", 42)
        assertNull(CoreIpc.decodeState(encoded).installedPrivacy)
    }

    @Test fun retainedModeRequiresACompleteLiveSnapshot() {
        val previous = RetainedConfiguration(RoutingMode.DIRECT, "fixture")
        val encoded = CoreIpc.encodeState(live.copy(retainedConfiguration = previous), null)
        assertEquals(previous, CoreIpc.decodeState(encoded).retainedConfiguration)
        for (payload in listOf(
            Bundle(encoded).apply { putString("state", "DISCONNECTED") },
            Bundle(encoded).apply { putString("retained_mode", "FUTURE") },
            Bundle(encoded).apply { remove("reload_failure") },
            CoreIpc.encodeState(live, null),
        )) assertNull(CoreIpc.decodeState(payload).retainedConfiguration)
    }

    @Test fun showsSavedModeApartFromInstalledAndDropsMissingIpcEvidence() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val decoded = CoreIpc.decodeState(CoreIpc.encodeState(live, null))
        val status = mutableStateOf(decoded)
        compose.setContent { TunIpModeEvidence(Ipv6Mode.IPV6_ONLY, status.value) }
        compose.onNodeWithText(context.getString(R.string.tun_ip_saved, "IPv6")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.tun_ip_installed, "IPv4")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.tun_ip_differs)).assertIsDisplayed()
        compose.runOnIdle {
            val absent = Bundle(CoreIpc.encodeState(live, null)).apply { remove("tun_ip_mode") }
            val future = Bundle(CoreIpc.encodeState(live, null)).apply { putString("tun_ip_mode", "FUTURE") }
            assertNull(CoreIpc.decodeState(future).installedTunIpMode)
            status.value = CoreIpc.decodeState(absent)
        }
        compose.onNodeWithText(context.getString(R.string.tun_ip_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.tun_ip_installed, "IPv4")).assertDoesNotExist()
    }

    @Test fun coreVersionIsExplicitAndRetiredOperationsDoNotPublish() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val revision = "e26714a"
        val pin = "e26714a181ac0e2fa803453c0a8e9a9ce94e31cb"
        val status = mutableStateOf(VpnRuntimeSnapshot())
        val refreshes = mutableListOf<Long>()
        val stale = CompletableDeferred<String?>()
        val fresh = CompletableDeferred<String?>()
        compose.setContent {
            CoreVersionEvidence(pin, status.value) {
                refreshes += it
                if (it == 41L) stale.await() else fresh.await()
            }
        }
        val button = compose.onNodeWithText(context.getString(R.string.core_version_read))
        val matched = context.getString(R.string.core_version_match, revision)
        val reading = context.getString(R.string.core_version_reading)
        button.assertIsNotEnabled()
        compose.onNodeWithText(pin).assertIsDisplayed()
        compose.runOnIdle { status.value = live }
        compose.runOnIdle { assertEquals(emptyList<Long>(), refreshes) }
        button.performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(reading).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { status.value = live.copy(revision = 42) }
        compose.runOnIdle { stale.complete(revision) }
        compose.onNodeWithText(matched).assertDoesNotExist()
        button.performClick()
        compose.runOnIdle { fresh.complete(revision) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(matched).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(41L, 42L), refreshes) }
    }
}
