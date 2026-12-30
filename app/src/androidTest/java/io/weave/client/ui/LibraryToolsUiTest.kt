package io.weave.client.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.verticalScroll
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

    @Test fun liveConnectionsFilterSeparatesMeasuredZeroFromMissingCounters() {
        val first = CoreConnection("a", 31, "", "tcp", "zero.example", "", emptyList(), 0, 0, "", true)
        val rows = listOf(first, first.copy(id = "b", destination = "missing.example", hasMeasuredCounters = false),
            first.copy(id = "c", destination = "active.example", uploadBytes = 12))
        val snapshot = CoreConnectionsSnapshot(rows, 12, 0)
        compose.setContent { WeaveTheme {
            ConnectionsScreen(onDismiss = {}, read = { snapshot }, close = { false }, closeAll = { false })
        } }
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        compose.waitUntil(8000) { compose.onAllNodesWithText("missing.example").fetchSemanticsNodes().isNotEmpty() }
        fun choose(resource: Int) {
            compose.onNodeWithTag("socket-tools").performClick()
            val option = compose.onNodeWithText(context.getString(resource))
            option.performScrollTo().performClick()
            compose.onNodeWithTag("library-apply").performClick()
        }
        choose(io.weave.client.R.string.library_counter_measured)
        compose.waitUntil(8000) { compose.onAllNodesWithText("missing.example").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("zero.example").assertIsDisplayed()
        compose.onNodeWithText("active.example").assertIsDisplayed()
        choose(io.weave.client.R.string.library_counter_missing)
        compose.waitUntil(8000) { compose.onAllNodesWithText("missing.example").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("zero.example").assertDoesNotExist()
        compose.onNodeWithText("active.example").assertDoesNotExist()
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

    @Test fun trafficCalendarExportsOnlySelectedMeasuredDayWithoutOpeningPicker() {
        val day = java.time.LocalDate.parse("2026-01-15").toEpochDay()
        fun row(epoch: Long, route: EvidenceRoute, down: Long) =
            TrafficDay(epoch, TrafficKey(EvidenceAxis.ROUTE, route.name), TrafficCount(down = down))
        val rows = listOf(row(day, EvidenceRoute.PROXY, 321), row(day - 1, EvidenceRoute.DIRECT, 123),
            row(day - 1, EvidenceRoute.REJECT, 0))
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { WeaveTheme {
            androidx.compose.foundation.layout.Column(
                androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())
            ) { TrafficCalendar(mapOf(day - 1 to TrafficCount(down = 123), day to TrafficCount(down = 321)), rows) }
        } }
        compose.onNodeWithContentDescription("2026-01-14").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(io.weave.client.R.string.local_traffic_day_export)).performScrollTo().performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithTag("export-preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("export-preview").assertTextContains("date,dimension,category", substring = true)
        compose.onNodeWithText("2026-01-14,ROUTE,\"DIRECT\",0,123,0").assertExists()
        compose.onNodeWithText("2026-01-14,ROUTE,\"REJECT\",0,0,0").assertExists()
        compose.onNodeWithText("2026-01-15,ROUTE,", substring = true).assertDoesNotExist()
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

    @Test fun refreshedCatalogKeepsCurrentComparisonSelection() {
        val initial = List(4) { ProxyNode("id-$it", "Tokyo-$it", "", "fixture", "HTTP", null) }
        val nodes = androidx.compose.runtime.mutableStateOf(initial)
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Test source", 4), nodes.value,
                SubscriptionEditorState(), SubscriptionHealthState(), false,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {})
        } }
        compose.onNodeWithTag("subscription-menu").performClick()
        compose.onNodeWithTag("node-compare").performScrollTo().performClick()
        val list=compose.onNodeWithTag("subscription-detail-list")
        for(id in listOf("id-0","id-1")) {
            list.performScrollToNode(hasTestTag("compare-$id"))
            compose.onNodeWithTag("compare-$id").performClick()
        }
        compose.onNodeWithTag("node-compare-show").assertIsEnabled()
        compose.runOnIdle { nodes.value=initial.map { if(it.id=="id-0") it.copy(alias="Fresh alias") else it } }
        compose.onNodeWithTag("node-compare-show").assertIsEnabled()
        compose.runOnIdle { nodes.value=nodes.value.filterNot { it.id=="id-0" } }
        compose.onNodeWithTag("node-compare-show").assertIsEnabled()
        compose.runOnIdle { nodes.value=nodes.value.filterNot { it.id=="id-1" } }
        compose.onNodeWithTag("node-compare-show").assertIsNotEnabled()
    }

    @Test fun pendingCatalogRetainsComparisonIntentWithoutResurrectingCancelledSelection() {
        val initial = List(4) { ProxyNode("id-$it", "Tokyo-$it", "", "fixture", "HTTP", null) }
        val refreshed = initial.map { if (it.id == "id-0") it.copy(name = "Fresh Tokyo-0") else it }
        val nodes = androidx.compose.runtime.mutableStateOf(initial)
        val pending = androidx.compose.runtime.mutableStateOf(false)
        val owner = androidx.compose.runtime.mutableStateOf(Subscription("fixture", "Test source", 4))
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        fun remove(name: String) = compose.onNodeWithContentDescription(
            context.getString(io.weave.client.R.string.library_remove, name)
        )
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(owner.value, nodes.value,
                SubscriptionEditorState(), SubscriptionHealthState(), false,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {}, nodesPending = pending.value)
        } }
        val button = compose.onNodeWithTag("node-compare-show")
        fun startComparison() {
            compose.onNodeWithTag("subscription-menu").performClick()
            compose.onNodeWithTag("node-compare").performScrollTo().performClick()
        }
        fun select(id: String) {
            val tag = "compare-$id"
            compose.onNodeWithTag("subscription-detail-list").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).performClick()
        }
        fun project(values: List<ProxyNode>, loading: Boolean) {
            compose.runOnIdle { nodes.value = values; pending.value = loading }
            compose.waitForIdle()
        }

        startComparison()
        select("id-0")
        select("id-1")
        button.performClick()
        remove("Tokyo-0").assertExists()
        remove("Tokyo-1").assertExists()
        project(emptyList(), true)
        remove("Tokyo-0").assertDoesNotExist()
        button.assertIsNotEnabled()
        project(refreshed, false)
        // The old effect cleared these IDs and closed the dialog on the pending empty list.
        remove("Fresh Tokyo-0").assertExists()
        remove("Tokyo-1").assertExists()
        remove("Tokyo-0").assertDoesNotExist()

        // A stale nonempty pending snapshot cannot open or show stale comparison rows.
        project(refreshed, true)
        remove("Fresh Tokyo-0").assertDoesNotExist()
        button.assertIsNotEnabled()
        project(refreshed.filterNot { it.id == "id-1" }, false)
        remove("Fresh Tokyo-0").assertExists()
        remove("Tokyo-1").assertDoesNotExist()
        project(emptyList(), true)
        project(emptyList(), false)
        remove("Fresh Tokyo-0").assertDoesNotExist()
        button.assertIsNotEnabled()

        // A user's explicit cancellation while pending must discard the remembered intent.
        project(initial, false)
        select("id-0")
        button.performClick()
        remove("Tokyo-0").assertExists()
        project(emptyList(), true)
        compose.onNodeWithTag("node-compare-cancel").performClick()
        project(initial, false)
        button.assertDoesNotExist()
        startComparison()
        select("id-1")
        button.assertIsEnabled()
        remove("Tokyo-1").assertDoesNotExist()
        button.performClick()
        remove("Tokyo-1").assertExists()
        remove("Tokyo-1").performClick()
        button.assertIsNotEnabled()
        select("id-1")
        button.performClick()
        remove("Tokyo-1").assertExists()

        // A different subscription with a colliding node ID never inherits selection or intent.
        project(emptyList(), true)
        compose.runOnIdle {
            owner.value = Subscription("other", "Other source", 4)
            nodes.value = List(4) { ProxyNode("id-$it", "Osaka-$it", "", "other", "HTTP", null) }
            pending.value = false
        }
        compose.waitForIdle()
        button.assertDoesNotExist()
        remove("Osaka-1").assertDoesNotExist()
    }

}
