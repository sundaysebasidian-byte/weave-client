package io.weave.client.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.ProbeHistory
import io.weave.client.core.quality.ProbeTransport
import io.weave.client.domain.ProxyNode
import io.weave.client.ui.theme.WeaveTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

class ProbeHistoryFilterUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pendingTransportReadDoesNotShowRowsFromPreviousFilter() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = AndroidProbeHistory.today()
        val oldRow = ProbeHistory.Daily(day - 1, 1, 1, 1, 120)
        val newRow = ProbeHistory.Daily(day, 1, 1, 1, 40)
        val requestedWifi = CompletableDeferred<Unit>()
        val finishWifi = CompletableDeferred<Unit>()
        val node = ProxyNode("fixture", "Fixture", "", "fixture-source", "http", null)

        compose.setContent {
            WeaveTheme {
                NodeProbeHistoryDialog(node.subscriptionId, node, null, readHistory = { filter ->
                    when (filter) {
                        ProbeTransport.ALL -> ProbeHistoryView(7, listOf(oldRow))
                        ProbeTransport.WIFI -> {
                            requestedWifi.complete(Unit)
                            finishWifi.await()
                            ProbeHistoryView(7, listOf(newRow))
                        }
                        else -> error("Unexpected filter")
                    }
                }) {}
            }
        }

        val previous = compose.onNodeWithTag("probe-day-${oldRow.day}")
        val matching = compose.onNodeWithTag("probe-day-${newRow.day}")
        previous.performScrollTo().assertIsDisplayed()
        try {
            compose.onNodeWithText(context.getString(R.string.net_wifi)).performScrollTo().performClick()
            compose.waitUntil(5_000) { requestedWifi.isCompleted }
            previous.assertDoesNotExist()
            matching.assertDoesNotExist()
            compose.onNodeWithTag("probe-history-reading-filter").assertExists()
        } finally {
            finishWifi.complete(Unit)
        }
        matching.performScrollTo().assertIsDisplayed()
        previous.assertDoesNotExist()
        compose.onNodeWithTag("probe-history-reading-filter").assertDoesNotExist()
    }

    @Test fun returningToOriginalTransportWaitsForNewReceipt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = AndroidProbeHistory.today()
        val a0 = ProbeHistory.Daily(day - 2, 1, 1, 1, 120)
        val a1 = ProbeHistory.Daily(day, 1, 1, 1, 40)
        val requestedWifi = CompletableDeferred<Unit>()
        val finishWifi = CompletableDeferred<Unit>()
        val requestedAgain = CompletableDeferred<Unit>()
        val finishAgain = CompletableDeferred<Unit>()
        val node = ProxyNode("fixture", "Fixture", "", "fixture-source", "http", null)
        var allReads = 0

        compose.setContent {
            WeaveTheme {
                NodeProbeHistoryDialog(node.subscriptionId, node, null, readHistory = { filter ->
                    when (filter) {
                        ProbeTransport.ALL -> if (allReads++ == 0) ProbeHistoryView(7, listOf(a0)) else {
                            requestedAgain.complete(Unit)
                            finishAgain.await()
                            ProbeHistoryView(7, listOf(a1))
                        }
                        ProbeTransport.WIFI -> {
                            requestedWifi.complete(Unit)
                            finishWifi.await()
                            error("Superseded WIFI result must never be displayed")
                        }
                        else -> error("Unexpected filter")
                    }
                }) {}
            }
        }
        val old = compose.onNodeWithTag("probe-day-${a0.day}")
        val new = compose.onNodeWithTag("probe-day-${a1.day}")
        old.performScrollTo().assertIsDisplayed()
        try {
            compose.onNodeWithText(context.getString(R.string.net_wifi)).performScrollTo().performClick()
            compose.waitUntil(5_000) { requestedWifi.isCompleted }
            old.assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.net_any)).performScrollTo().performClick()
            compose.waitUntil(5_000) { requestedAgain.isCompleted }
            old.assertDoesNotExist()
            new.assertDoesNotExist()
            compose.onNodeWithTag("probe-history-reading-filter").assertExists()
        } finally {
            finishWifi.complete(Unit)
            finishAgain.complete(Unit)
        }
        new.performScrollTo().assertIsDisplayed()
        old.assertDoesNotExist()
    }
}
