package io.weave.client.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.weave.client.subscription.ManualProtocol
import io.weave.client.subscription.ManualProxyDraft
import io.weave.client.subscription.SubscriptionRepository
import io.weave.client.ui.theme.WeaveTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

class ManualNodeSaveUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pendingSaveDisablesManualOptionsAndFailureRestoresThem() {
        assertPendingSaveLocksOptions(
            fixture(
                ManualProtocol.VLESS,
                password = "00000000-0000-4000-8000-000000000001",
                tls = true,
            ),
            "TLS", "WS", "UDP · Auto",
        )
    }

    @Test fun pendingShadowsocksSaveDisablesCipherAndFailureRestoresIt() {
        assertPendingSaveLocksOptions(
            fixture(ManualProtocol.SHADOWSOCKS, password = "test-only", cipher = "aes-128-gcm"),
            "aes-128-gcm",
        )
    }

    private fun fixture(
        protocol: ManualProtocol, password: String, tls: Boolean = false, cipher: String = "",
    ) = ManualProxyDraft(
        protocol = protocol,
        name = "Fixture", host = "fixture.example", port = "443", user = "",
        password = password, tls = tls, sni = "", cipher = cipher,
    )

    private fun assertPendingSaveLocksOptions(draft: ManualProxyDraft, vararg labels: String) {
        val saveStarted = CompletableDeferred<Unit>()
        val finishSave = CompletableDeferred<Unit>()
        compose.setContent {
            WeaveTheme {
                ManualNodeDialog(
                    id = "fixture", copying = false,
                    load = { SubscriptionRepository.ManualEditor(draft, "fixture-rev", "fixture-epoch") },
                    save = { _, _ ->
                        saveStarted.complete(Unit)
                        finishSave.await()
                        error("Fixture save failed")
                    },
                    close = { error("No successful save in this test") },
                )
            }
        }

        val save = compose.onNodeWithTag("manual-node-save")
        val options = labels.map { compose.onNodeWithText(it) }
        options.forEach { it.assertIsEnabled() }

        try {
            save.performClick()
            compose.waitUntil(5_000) { saveStarted.isCompleted }
            save.assertIsNotEnabled()
            options.forEach { it.assertIsNotEnabled() }
        } finally {
            finishSave.complete(Unit)
        }

        save.assertIsEnabled()
        options.forEach { it.assertIsEnabled() }
    }
}
