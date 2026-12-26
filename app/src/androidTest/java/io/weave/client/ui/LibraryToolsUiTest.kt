package io.weave.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import io.weave.client.domain.*
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.CoreConnectionsSnapshot
import io.weave.client.core.diagnostics.EvidenceAxis
import io.weave.client.core.diagnostics.EvidenceRoute
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.core.diagnostics.TrafficDay
import io.weave.client.core.diagnostics.TrafficKey
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LibraryToolsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun groupDrillDownAndReturn() {
        val first = CoreConnection("a", 31, "", "tcp", "first.example", "", emptyList(), 1, 1, "", true)
        val snapshot = CoreConnectionsSnapshot(listOf(first, first.copy(id = "b", uid = 32, destination = "other.example")), 2, 2)
        compose.setContent {
            WeaveTheme {
                ConnectionsScreen(onDismiss = {}, read = { snapshot }, close = { false }, closeAll = { false })
            }
        }
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithTag("socket-apps")
            .assertContentDescriptionEquals(context.getString(io.weave.client.R.string.auto_group_apps))
            .assertTextEquals(context.getString(io.weave.client.R.string.net_apps)).performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("socket-uid-31").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("socket-uid-31").performClick()
        compose.onNodeWithText("first.example").assertIsDisplayed()
        compose.onNodeWithText("other.example").assertDoesNotExist()
        compose.onNodeWithTag("socket-apps").performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("socket-uid-32").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("socket-uid-32").assertIsDisplayed()
    }

    @Test fun filterAndFoldLogWithoutRestarting() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        compose.setContent {
            WeaveTheme {
                LogsScreen(onDismiss = {}) { _, emit ->
                    calls.incrementAndGet()
                    repeat(3) { emit(io.weave.client.core.diagnostics.CoreLogLine("info", "target")) }
                    emit(io.weave.client.core.diagnostics.CoreLogLine("info", "other"))
                    kotlinx.coroutines.awaitCancellation()
                }
            }
        }
        compose.waitUntil(8000) { compose.onAllNodesWithText("INFO  other").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("log-tools").performClick()
        compose.onNodeWithTag("log-query").performTextInput("Target")
        compose.onNodeWithTag("log-fold").performScrollTo().performClick()
        compose.onNodeWithTag("library-apply").performClick()
        compose.onNodeWithText("×3  INFO  target").assertIsDisplayed()
        compose.onNodeWithText("INFO  other").assertDoesNotExist()
        assertEquals(1, calls.get())
    }

    @Test fun peakDayCrossesMonthAndKeepsPinnedDate() {
        val early = java.time.LocalDate.parse("2026-01-31").toEpochDay()
        val totals = mapOf(
            early to io.weave.client.core.diagnostics.TrafficCount(100, 20),
            early + 1 to io.weave.client.core.diagnostics.TrafficCount(5, 4),
        )
        compose.setContent { WeaveTheme { TrafficCalendar(totals, emptyList()) } }
        compose.onNodeWithTag("traffic-pin").performClick()
        compose.onNodeWithTag("traffic-peak").performClick()
        compose.onNodeWithTag("traffic-delta").assertExists()
        compose.onNodeWithText("2026-02-01 → 2026-01-31").assertExists()
        compose.onNodeWithTag("traffic-pin").performClick()
        compose.onNodeWithTag("traffic-delta").assertDoesNotExist()
    }

    @Test fun trafficCalendarShowsAllMeasuredRoutesForSelectedDay() {
        val day = java.time.LocalDate.parse("2026-01-15").toEpochDay()
        fun row(epoch: Long, route: EvidenceRoute, down: Long) =
            TrafficDay(epoch, TrafficKey(EvidenceAxis.ROUTE, route.name), TrafficCount(down = down))
        val rows = listOf(
            row(day, EvidenceRoute.DIRECT, 10), row(day, EvidenceRoute.PROXY, 20),
            row(day, EvidenceRoute.REJECT, 30), row(day, EvidenceRoute.UNKNOWN, 40),
            row(day - 1, EvidenceRoute.UNKNOWN, 999), row(day - 1, EvidenceRoute.REJECT, 0),
        )
        compose.setContent { WeaveTheme {
            TrafficCalendar(mapOf(day - 1 to TrafficCount(down = 999), day to TrafficCount(down = 100)), rows)
        } }
        fun routeHasText(route: String, text: String) =
            compose.onNode(hasAnyAncestor(hasTestTag("traffic-day-route-$route")) and hasText(text))
        for ((route, down) in listOf("DIRECT" to 10, "PROXY" to 20, "REJECT" to 30, "UNKNOWN" to 40)) {
            routeHasText(route, "↓ $down B  ↑ 0 B").assertExists()
        }
        routeHasText("UNKNOWN", "↓ 999 B  ↑ 0 B").assertDoesNotExist()

        compose.onNodeWithContentDescription("2026-01-14").performClick()
        routeHasText("UNKNOWN", "↓ 999 B  ↑ 0 B").assertExists()
        routeHasText("REJECT", "↓ 0 B  ↑ 0 B").assertExists()
        routeHasText("DIRECT", "—").assertExists()
        routeHasText("PROXY", "—").assertExists()
    }

    @Test fun compareCapsSelectionAndAllowsReplacement() {
        val nodes = List(4) { ProxyNode("id-$it", "Tokyo-$it", "", "fixture", "HTTP", null) }
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Test source", 4), nodes,
                SubscriptionEditorState(), SubscriptionHealthState(), false,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {})
        } }
        compose.onNodeWithTag("subscription-menu").performClick()
        compose.onNodeWithTag("node-compare").performScrollTo().performClick()
        val list = compose.onNodeWithTag("subscription-detail-list")
        fun box(index: Int): SemanticsNodeInteraction {
            val tag = "compare-id-$index"
            list.performScrollToNode(hasTestTag(tag))
            return compose.onNodeWithTag(tag)
        }
        repeat(3) { box(it).performClick() }
        box(3).assertIsNotEnabled()
        box(1).performClick()
        box(3).assertIsEnabled().performClick()
        compose.onNodeWithTag("node-compare-show").performClick()
        compose.onAllNodesWithText("—").assertCountEquals(9)
    }

    @Test fun confirmMatchingOnly() {
        var selected = emptySet<String>()
        val plan = Subscription("a", "Alpha", 1, quota = SubscriptionQuota(98, 100, null), remote = true)
        compose.setContent {
            WeaveTheme {
                SubscriptionsScreen(
                    listOf(plan, plan.copy(id = "b", name = "Bravo"), plan.copy(id = "c", enabled = false),
                        // Search and filters appear from five subscriptions on.
                        plan.copy(id = "d", name = "Delta"), plan.copy(id = "e", name = "Echo")),
                    emptyList(), {}, {}, {}, SubscriptionRefreshState(), { error("global refresh") }, {},
                    PaddingValues(0.dp), onRefreshMatching = { selected = it },
                )
            }
        }
        compose.onNodeWithTag("plan-tools").performClick()
        compose.onNodeWithTag("library-apply").performClick()
        compose.onNodeWithTag("subscription-search").performTextInput("Alpha")
        compose.onNodeWithTag("plan-refresh").performClick()
        compose.runOnIdle { assertEquals(emptySet<String>(), selected) }
        compose.onNodeWithTag("plan-confirm").performClick()
        compose.runOnIdle { assertEquals(setOf("a"), selected) }
    }
}
