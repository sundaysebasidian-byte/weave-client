package io.weave.client.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.engine.NodeHealthAggregator
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.domain.ProxyNode
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ProbeHistoryJourneyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun manualHistoryStartsOffAndClearsWithoutAcceptingLateWrites() {
        check(InstrumentationRegistry.getArguments().getString("isolatedLocalHistoryTest") == "true")
        val instrument = InstrumentationRegistry.getInstrumentation()
        val emulator = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrument.uiAutomation.executeShellCommand("getprop ro.kernel.qemu"),
        ).bufferedReader().use { it.readText().trim() == "1" }
        check(emulator) { "Use only a fresh disposable emulator" }
        val context = instrument.targetContext
        val archive = AndroidProbeHistory.archive(context)
        val day = AndroidProbeHistory.today()
        check(archive.consent() == null)
        val node = ProxyNode("history-fixture-node", "Fixture", "", "history-fixture", "http", null)
        val checkTime = mutableStateOf<Long?>(null)
        val show = mutableStateOf(true)
        fun selected(days: Int) = runCatching { compose.onNodeWithTag("probe-retain-$days").assertIsSelected() }.isSuccess
        try {
            compose.setContent { WeaveTheme {
                if (show.value) NodeProbeHistoryDialog(node.subscriptionId, node, checkTime.value) { show.value = false }
            } }
            compose.waitUntil(15_000) { selected(0) }
            compose.onNodeWithTag("probe-retain-7").performClick()
            compose.waitUntil(15_000) { selected(7) }
            val token = checkNotNull(archive.consent()).token
            val now = System.currentTimeMillis()
            val failure = NodeHealthSnapshot(node.name, node.protocol, null)
            val measured = NodeHealthAggregator.aggregate(listOf(listOf(failure, failure), emptyList(), listOf(failure)))
            archive.record(token, day, day, now, node.subscriptionId, measured, listOf(node))
            compose.runOnIdle { checkTime.value = now }
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithText(context.getString(R.string.probe_history_counts, 1, 0, 1, "—")).assertExists() }.isSuccess
            }
            compose.onNodeWithTag("probe-clear").performScrollTo().performClick()
            compose.onNodeWithTag("probe-confirm-clear").performClick()
            compose.waitUntil(15_000) { runCatching {
                compose.onNodeWithText(context.getString(R.string.probe_history_empty)).assertExists()
            }.isSuccess }
            archive.record(token, day, day, now, node.subscriptionId, measured, listOf(node))
            assertTrue(archive.daily(day, now, node.subscriptionId, node.id)!!.isEmpty())
            compose.onNodeWithContentDescription("返回").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("node-probe-history").fetchSemanticsNodes().isEmpty() }
        } finally {
            archive.configure(0, AndroidProbeHistory.today())
        }
    }
}
