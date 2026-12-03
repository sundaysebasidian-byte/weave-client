package io.weave.client.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.BuildConfig
import io.weave.client.R
import io.weave.client.data.LanShareGrantStore
import io.weave.client.data.TrustedLanStore
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HotspotDeviceManagementUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun offlineDevicePageCanRevokeAnEarlierGatewayWithoutExposingCredentials() {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(BuildConfig.DEBUG && InstrumentationRegistry.getArguments().getString("isolatedRoutingTest") == "true")
        val app = inst.targetContext
        val trust = TrustedLanStore(app)
        val store = LanShareGrantStore(app)
        check(!trust.policy().restricted && store.active().isEmpty()) { "Use a clean fixture profile" }
        val fixture = store.create(null, 180_000, 256 * 1024, label = "Fixture tablet", hotspotAddress = "192.168.173.1")
        try {
            trust.pinHotspot()
            compose.setContent { WeaveTheme {
                LanProxySharingDialog(false, null, {}, {}, onDismiss = {})
            } }
            compose.onNodeWithTag("share-devices").performClick()
            val open = app.getString(R.string.share_manage_devices)
            compose.waitUntil(10_000) { compose.onAllNodesWithText(open).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(open).performClick()
            val revoke = app.getString(R.string.share_revoke)
            compose.waitUntil(10_000) { compose.onAllNodesWithText(revoke).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Fixture tablet", substring = true).assertExists()
            compose.onNodeWithText(fixture.password, substring = true).assertDoesNotExist()
            compose.onNodeWithText(revoke).performClick()
            compose.waitUntil(10_000) { store.active().none { it.user == fixture.user } }
            assertTrue(LanShareGrantStore(app).active().none { it.user == fixture.user })
        } finally {
            trust.clear()
            store.remove(fixture.user)
        }
    }
}
