package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.*
import io.weave.client.ui.theme.WeaveTheme
import io.weave.client.subscription.SubscriptionOptions
import io.weave.client.subscription.SubscriptionSecretStore
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private const val LIB_NOW = 1_800_000_000_000L
private const val LIB_DAY = 86_400_000L

private fun libSub(id: String, name: String, remote: Boolean, quota: SubscriptionQuota? = null) =
    Subscription(id, name, 3, quota, LIB_NOW - 5 * 60_000L, remote)

// a: remote with a bar; b/c: local files; d: expiry-only (no total) due in 3 days; e: expired, usage only.
private val LIBRARY = listOf(
    libSub("a", "Alpha Cloud", true, SubscriptionQuota(1_000, 10_000, LIB_NOW + 30 * LIB_DAY)),
    libSub("b", "Bravo File", false),
    libSub("c", "alpha Local", false),
    libSub("d", "Delta Expiry", true, SubscriptionQuota(0, 0, LIB_NOW + 3 * LIB_DAY)),
    libSub("e", "Echo Expired", true, SubscriptionQuota(500, 0, LIB_NOW - LIB_DAY)),
)
private val LIB_IDS = LIBRARY.map { it.id }

/** Fake callbacks, a fixed clock and local fixtures only: no service, view model, network, VPN or permission. */
class SubscriptionLibraryUiTest {
    @get:Rule val compose = createComposeRule()

    private val now = mutableStateOf(LIB_NOW)
    private val subscriptions = mutableStateOf(LIBRARY)
    private val language = mutableStateOf(WeaveLanguage.ENGLISH)
    private var regional: ReleasedAppCopy? = null
    private val refresh = mutableStateOf(SubscriptionRefreshState())
    private var bulk = 0
    private var stopped = 0
    private var failedOnly = 0
    private var retried = emptySet<String>()
    private val rows = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val reselectRevision = mutableStateOf(0)
    private var widthDp = 360
    private var fontScale = 1f
    private var density = 1f

    @Composable private fun Harness() {
        density = LocalDensity.current.density
        CompositionLocalProvider(
            LocalWeaveLanguage provides language.value,
            LocalReleasedAppCopy provides regional,
            LocalDensity provides Density(density, fontScale),
        ) {
            WeaveTheme {
                Box(Modifier.requiredWidth(widthDp.dp).fillMaxHeight().testTag("harness")) {
                    SubscriptionsScreen(subscriptions.value, emptyList(), {}, {}, {}, refresh.value, { bulk++ },
                        { opened += it }, PaddingValues(0.dp), { rows += it }, { ids -> failedOnly++; retried = ids }, now.value,
                        reselectRevision = reselectRevision.value,
                        onCancelRefresh = {
                            stopped++
                            refresh.value = refresh.value.copy(running = false, canCancel = false, message = "已停止订阅刷新")
                        },
                    )
                }
            }
        }
    }

    private fun start() = compose.setContent { Harness() }

    @Test fun subscriptionOptionsValidatePrivateFieldsAndRequireConnectionForRetry() {
        val connected = mutableStateOf(false)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arabic = checkNotNull(PackagedAppLocale.readChoice(context, PackagedLocaleChoice("ar-EG", "العربية"))).copy
        var submitted: SubscriptionOptions? = null
        val initial = SubscriptionSecretStore.OptionsEditor("epoch", "generation", null, SubscriptionOptions.DEFAULT)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.5f),
                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl,
                LocalReleasedAppCopy provides arabic) {
                WeaveTheme {
                    SubscriptionOptionsSheet("id", true, connected.value, { initial },
                        { _, _, options -> submitted = options }, {})
                }
            }
        }
        val retry = compose.onNodeWithTag("subscription-auto-retry")
        val save = compose.onNodeWithTag("subscription-options-save")
        val agent = compose.onNodeWithTag("subscription-user-agent")
        val words = compose.onNodeWithTag("subscription-hidden-words")
        retry.assertIsOff().assertIsNotEnabled()
        save.assertIsNotEnabled()
        compose.runOnIdle { connected.value = true }
        retry.performScrollTo().performClick().assertIsOn()
        agent.performScrollTo().performTextReplacement("X".repeat(257))
        save.assertIsNotEnabled()
        agent.performTextReplacement("Fixture/1")
        words.performScrollTo().performTextReplacement("Test, Hidden")
        save.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SubscriptionOptions("Fixture/1", true, listOf("Test", "Hidden")), submitted) }
    }

    @Test fun literalSuggestionsAndHiddenCountFollowThisSubscription() {
        val editor = SubscriptionSecretStore.OptionsEditor("epoch", "generation", null, SubscriptionOptions.DEFAULT,
            nodeNames = listOf("官网 Traffic", "TRAFFIC", "套餐到期", "Test"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
            WeaveTheme { SubscriptionOptionsSheet("one", false, false, { editor }, { _, _, _ -> }, {}) }
        } }
        fun count(value: Int) = compose.onNodeWithTag("subscription-hidden-preview")
            .assertTextEquals(context.getString(io.weave.client.R.string.hidden_node_count, value))
        compose.onNodeWithTag("subscription-hidden-preview").assertDoesNotExist()
        compose.onNodeWithText("剩余流量").assertDoesNotExist()
        compose.onNodeWithText("expire").assertDoesNotExist()
        compose.onNodeWithText("官网").performScrollTo().performClick()
        count(1)
        compose.onNodeWithText("traffic").performScrollTo().performClick()
        count(2)
        compose.onNodeWithText("套餐到期").performScrollTo().performClick()
        count(3)
        compose.onNodeWithTag("subscription-hidden-words").performScrollTo().performTextReplacement("Test")
        count(1)
    }

    @Test fun unreadableOptionsOfferResetWithoutInventingSuggestions() {
        val initial = SubscriptionSecretStore.OptionsEditor("epoch", null, null, SubscriptionOptions.DEFAULT,
            unreadable = true, nodeNames = listOf("Test", "Example"))
        var submitted: SubscriptionOptions? = null
        compose.setContent { WeaveTheme {
            SubscriptionOptionsSheet("one", true, false, { initial }, { _, _, value -> submitted = value }, {})
        } }
        compose.onNodeWithTag("subscription-options-unreadable").assertIsDisplayed()
        compose.onNodeWithTag("subscription-word-suggestions").assertDoesNotExist()
        compose.onNodeWithTag("subscription-auto-retry").assertIsOff()
        compose.onNodeWithTag("subscription-options-save").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SubscriptionOptions.DEFAULT, submitted) }
    }

    @Test fun holdingTheDragAtTheEdgeMovesBeyondTheInitialViewport() {
        val rows = List(80) { libSub("s$it", "Test $it", true) }
        var saved: List<String>? = null
        compose.setContent { WeaveTheme {
            SubscriptionOrderSheet(rows, "epoch", {}) { _, _, order -> saved = order }
        } }
        val list = compose.onNodeWithTag("subscription-order")
        val bounds = list.fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithTag("subscription-drag-s0").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithTag("subscription-drag-s1").fetchSemanticsNode().boundsInRoot
        val initiallyVisible = kotlin.math.ceil(bounds.height / (second.top - first.top)).toInt()
        val start = first.center - bounds.topLeft
        compose.mainClock.autoAdvance = false
        try {
            list.performTouchInput {
                down(start)
                moveTo(Offset(start.x, height - 2f))
            }
            compose.mainClock.advanceTimeBy(900)
            list.performTouchInput { up() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithTag("subscription-order-save").performClick()
        compose.runOnIdle {
            val order = requireNotNull(saved)
            assertTrue(order.indexOf("s0") >= initiallyVisible)
            assertEquals(rows.drop(1).map { it.id }, order - "s0")
        }
    }

    @Test fun reorderWithAccessibleButtonsAndRestoreDraft() {
        val restoration = StateRestorationTester(compose)
        var saved: List<String>? = null
        val original = LIBRARY.take(2)
        restoration.setContent { WeaveTheme {
            SubscriptionOrderSheet(original, "epoch", {}) { _, _, order -> saved = order }
        } }
        compose.onNodeWithTag("subscription-up-a").assertIsNotEnabled()
        compose.onNodeWithTag("subscription-down-a").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("subscription-down-a").assertIsNotEnabled()
        compose.onNodeWithTag("subscription-order-save").performClick()
        compose.runOnIdle { assertEquals(original.reversed().map { it.id }, saved) }
    }

    @Test fun dragHandleMovesTheSelectedSubscription() {
        var saved: List<String>? = null
        val original = LIBRARY.take(2)
        compose.setContent { WeaveTheme {
            SubscriptionOrderSheet(original, "epoch", {}) { _, _, order -> saved = order }
        } }
        compose.onNodeWithTag("subscription-drag-a").performTouchInput {
            swipe(center, center + Offset(0f, height * 1.25f))
        }
        compose.onNodeWithTag("subscription-order-save").performClick()
        compose.runOnIdle { assertEquals(listOf("b", "a"), saved) }
    }

    @Test fun totalsRequireTwoSourcesAndProxyRetryIsSeparate() {
        var retried: String? = null
        val items = mutableStateOf(listOf(libSub("a", "Alpha", true, SubscriptionQuota(1, 3, null))))
        val connected = mutableStateOf(false)
        compose.setContent { WeaveTheme {
            SubscriptionsScreen(items.value, emptyList(), {}, {}, {}, SubscriptionRefreshState(
                results = listOf(SubscriptionRefreshResult("a", "Alpha", false))), {}, {}, PaddingValues(0.dp),
                onRefreshSubscription = { error("wrong action") },
                onProxyRetry = if (connected.value) ({ id -> retried = id }) else null)
        } }
        tag("subscription-totals").assertDoesNotExist()
        card("a")
        tag("subscription-proxy-retry-a").assertDoesNotExist()
        compose.runOnIdle {
            items.value += libSub("b", "Beta", false)
            connected.value = true
        }
        scrollTo("subscription-totals")
        tag("subscription-totals").assertIsDisplayed()
        scrollTo("subscription-proxy-retry-a")
        tag("subscription-proxy-retry-a").performClick()
        compose.runOnIdle { assertEquals("a", retried) }
    }

    @Test fun quotaDateAndStatusUseVerifiedRegionalCopy() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        regional = checkNotNull(PackagedAppLocale.readChoice(target, PackagedLocaleChoice("es-MX", "Español"))).copy
        start()
        scrollTo("subscription-card-a")
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.forLanguageTag("es-MX"))
            .format(Date(LIB_NOW + 30 * LIB_DAY))
        assertEquals("$date Vencimiento", textOf("subscription-expiry-a"))
    }

    @Test fun bulkRefreshCanStopWithoutClearingCommittedRows() {
        refresh.value = SubscriptionRefreshState(running = true, total = 2, completed = 1,
            results = listOf(result("a", "Alpha Cloud", true)), canCancel = true)
        start()
        compose.onNodeWithText(en("取消")).performClick()
        compose.runOnIdle {
            assertEquals(1, stopped)
            assertEquals(1, refresh.value.completed)
            assertTrue(refresh.value.results.single().succeeded)
        }
        compose.onNodeWithText(en("已停止订阅刷新")).assertIsDisplayed()
        compose.onNodeWithText(en("取消")).assertDoesNotExist()
    }

    @Test fun reviewRequiredIsNotAnUpdateFailureAndTheRefreshActionRemainsReachable() {
        refresh.value = SubscriptionRefreshState(total = 1, results = listOf(
            SubscriptionRefreshResult("a", "Alpha Cloud", false, reviewRequired = true),
        ))
        start()
        scrollTo("subscription-card-a")
        compose.onNodeWithText(en("需确认更新"), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(en("更新失败"), useUnmergedTree = true).assertDoesNotExist()
        inCard("subscription-refresh", "a").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("a"), rows) }
    }
    private fun tag(t: String) = compose.onNodeWithTag(t, useUnmergedTree = true)
    private fun en(source: String) = localizeWeaveText(source, WeaveLanguage.ENGLISH)
    private fun textOf(t: String) = tag(t).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
    private fun result(id: String, name: String, ok: Boolean) = SubscriptionRefreshResult(id, name, ok)

    // The LazyColumn composes only what is near the viewport, so every query scrolls to its owner first.
    private fun list() = compose.onNodeWithTag("subscription-list")
    private fun top() = list().performScrollToIndex(0)
    private fun scrollTo(t: String) = list().performScrollToNode(hasTestTag(t))
    private fun card(id: String) = tag("subscription-card-$id").also { scrollTo("subscription-card-$id") }
    private fun inCard(prefix: String, id: String): SemanticsNodeInteraction {
        scrollTo("subscription-card-$id")
        return tag("$prefix-$id")
    }
    private fun find(t: String): SemanticsNodeInteraction {
        scrollTo("subscription-search")
        return tag(t)
    }

    /** The spoken result count, then each expected card reached by scrolling; the rest must be absent. */
    private fun assertShown(vararg expected: String) {
        scrollTo("subscription-search")
        // Only a narrowed list says how many it shows.
        if (expected.size == LIB_IDS.size) tag("subscription-count").assertDoesNotExist()
        else tag("subscription-count").assertTextContains(en("显示 ${expected.size} / ${LIB_IDS.size} 个订阅"), substring = true)
        expected.forEach { card(it).assertExists() }
        (LIB_IDS - expected.toSet()).forEach { tag("subscription-card-$it").assertDoesNotExist() }
    }

    @Test fun reselectingTheLibraryRevealsEverySourceWithoutOpeningACard() {
        start()
        find("subscription-filter-LOCAL").performClick()
        find("subscription-search").performTextInput("alpha")
        assertShown("c")
        compose.runOnIdle { reselectRevision.value++ }
        assertShown(*LIB_IDS.toTypedArray())
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
    }

    @Test fun searchAndSourceFilterCombineAndKeepOriginalOrder() {
        start()
        assertShown(*LIB_IDS.toTypedArray())
        find("subscription-search").performTextInput("  ALPHA ")
        assertShown("a", "c")
        find("subscription-filter-REMOTE").performClick()
        assertShown("a")
        find("subscription-filter-LOCAL").performClick()
        assertShown("c")
        find("subscription-filter-ALL").performClick()
        assertShown("a", "c")
    }

    @Test fun finishingSubscriptionSearchHidesKeyboardButKeepsTheResult() {
        start()
        val search = find("subscription-search")
        search.performClick().assertIsFocused()
        search.performTextInput("Cloud Alpha")
        search.performImeAction()
        search.assertIsNotFocused()
        assertShown("a")
        captureUxJourney(list(), "ux10-subscription-search.png")
    }

    @Test fun noMatchOffersClearInsteadOfOnboardingAndClearRestoresList() {
        start()
        find("subscription-search").performTextInput("zzz")
        assertShown()
        scrollTo("subscription-no-match")
        tag("subscription-no-match").assertExists()
        compose.onNodeWithText(en("还没有订阅"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(en("添加订阅链接、文件或二维码"), useUnmergedTree = true).assertDoesNotExist()
        tag("subscription-clear-filters").performClick()
        assertShown(*LIB_IDS.toTypedArray())
        tag("subscription-no-match").assertDoesNotExist()
    }

    @Test fun searchAndFilterSurviveStateRestoration() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Harness() }
        find("subscription-search").performTextInput("alpha")
        find("subscription-filter-REMOTE").performClick()
        restoration.emulateSavedInstanceStateRestore()
        assertShown("a")
        find("subscription-search").assertTextContains("alpha")
    }

    @Test fun rowUpdateIsSeparateFromOpeningDetailAndOnlyRemoteRowsHaveIt() {
        start()
        inCard("subscription-refresh", "a").assertIsEnabled().performClick()
        assertEquals(listOf("a"), rows)
        assertEquals(emptyList<String>(), opened)
        card("a").performTouchInput { click(Offset(centerX, 6f)) }
        assertEquals(listOf("a"), opened)
        assertEquals(listOf("a"), rows)
        assertEquals(0, bulk)
        listOf("b", "c").forEach { inCard("subscription-refresh", it).assertDoesNotExist() }
    }

    @Test fun runningDisablesRowAndBulkActionsAndRemovesRetry() {
        refresh.value = SubscriptionRefreshState(running = true, total = 3, completed = 1, currentName = "Alpha Cloud",
            currentId = "a", results = listOf(result("d", "Delta Expiry", false)))
        start()
        top()
        tag("subscription-refresh-all").assertIsNotEnabled().performClick()
        listOf("a", "d").forEach { inCard("subscription-refresh", it).assertIsNotEnabled().performClick() }
        assertEquals(0, bulk)
        assertEquals(emptyList<String>(), rows)
        top()
        tag("subscription-retry-failed").assertDoesNotExist()
        inCard("subscription-outcome", "a").assertTextContains(en("正在刷新"))
    }

    @Test fun failedOnlyRetryUsesItsOwnCallbackAndNeverBulk() {
        refresh.value = SubscriptionRefreshState(total = 3, completed = 2, failed = 1, message = "Fixture: one update failed",
            results = listOf(result("a", "Alpha Cloud", true), result("d", "Delta Expiry", false)))
        start()
        top()
        tag("subscription-refresh-failed").assertTextContains("Delta Expiry", substring = true)
        inCard("subscription-outcome", "d").assertTextContains(en("更新失败"))
        inCard("subscription-outcome", "a").assertTextContains(en("已更新"))
        top()
        tag("subscription-retry-failed").performClick()
        assertEquals(1, failedOnly)
        assertEquals(0, bulk)
        top()
        tag("subscription-refresh-all").performClick()
        assertEquals(1, bulk)
        assertEquals(1, failedOnly)
    }

    @Test fun newerReviewOrSuccessRetiresTheOldFailedOnlyAction() {
        refresh.value = SubscriptionRefreshState(total = 2, failed = 2, message = ReloadRequestWarning, results = listOf(
            result("a", "Alpha Cloud", false),
            result("d", "Delta Expiry", false),
            result("a", "Alpha Cloud", true),
            SubscriptionRefreshResult("d", "Delta Expiry", false, reviewRequired = true),
        ))
        start()
        top()
        tag("subscription-retry-failed").assertDoesNotExist()
        compose.onNodeWithText(en("重试")).assertDoesNotExist()
        compose.onNodeWithText(en(ReloadRequestWarning)).assertIsDisplayed()
        inCard("subscription-outcome", "a").assertTextContains(en("已更新"))
        inCard("subscription-outcome", "d").assertTextContains(en("需确认更新"))
        compose.runOnIdle {
            refresh.value = SubscriptionRefreshState(
                failed = 1, message = "Saved", results = listOf(result("a", "Alpha Cloud", true)),
            )
        }
        top()
        compose.onNodeWithText("Saved").assertIsDisplayed()
        compose.onNodeWithText(en("重试")).assertDoesNotExist()
        assertEquals(0, bulk)
    }

    @Test fun retryNoticeTracksRenamesDeletionsAndLocalReplacementsAcrossSearch() {
        refresh.value = SubscriptionRefreshState(total = 3, failed = 3, results = listOf(
            result("a", "Alpha Cloud", false),
            result("d", "Delta Expiry", false),
            result("e", "Echo Expired", false),
        ))
        start()
        find("subscription-search").performTextReplacement("Bravo")
        compose.runOnIdle {
            subscriptions.value = LIBRARY.filterNot { it.id == "a" }.map {
                when (it.id) {
                    "d" -> it.copy(name = "Updated provider")
                    "e" -> it.copy(remote = false)
                    else -> it
                }
            }
        }
        top()
        tag("subscription-refresh-failed").assertTextContains("Updated provider", substring = true)
        compose.onNodeWithText("Alpha Cloud", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Echo Expired", substring = true).assertDoesNotExist()
        tag("subscription-retry-failed").performClick()
        assertEquals(1, failedOnly)
        assertEquals(setOf("d"), retried)
        compose.runOnIdle { subscriptions.value = subscriptions.value.filterNot { it.id == "d" } }
        top()
        tag("subscription-retry-failed").assertDoesNotExist()
        compose.onNodeWithText(en("重试")).assertDoesNotExist()
        assertEquals(0, bulk)
    }

    @Test fun legacyFailureWithoutResultsKeepsWholeListRetry() {
        refresh.value = SubscriptionRefreshState(failed = 1, message = "Fixture: unavailable")
        start()
        top()
        compose.onNodeWithText(en("重试")).performClick()
        assertEquals(1, bulk)
        assertEquals(0, failedOnly)
        tag("subscription-retry-failed").assertDoesNotExist()
    }

    @Test fun expiryShowsWithoutTotalAndNoLimitIsNeverUnlimitedOrZeroLeft() {
        start()
        inCard("subscription-expiry", "d").assertTextContains(en("即将到期"), substring = true)
        inCard("subscription-usage", "d").assertDoesNotExist()
        inCard("subscription-expiry", "e").assertTextContains(en("已到期"), substring = true)
        scrollTo("subscription-card-e")
        val used = textOf("subscription-usage-e")
        assertTrue(used, !used.contains("/") && !used.contains("unlimited", ignoreCase = true))
        inCard("subscription-expiry", "a").assertTextContains(en("到期"), substring = true)
        assertTrue(textOf("subscription-usage-a").contains("/"))
        inCard("subscription-expiry", "b").assertDoesNotExist()
    }

    @Test fun expiryDoesNotTurnPartialUsageIntoAnExhaustedQuota() {
        subscriptions.value = listOf(libSub("old", "Expired", true, SubscriptionQuota(25, 100, LIB_NOW - LIB_DAY)))
        start()
        scrollTo("subscription-card-old")
        val usage = tag("subscription-quota-old").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.25f, usage.current, 0.001f)
    }

    @Test fun quotaTextAndAccessibilityFollowChangedBytes() {
        start()
        val next = LIBRARY.first().copy(quota = checkNotNull(LIBRARY.first().quota).copy(usedBytes = 6_144, totalBytes = 16_384))
        compose.runOnIdle { subscriptions.value = listOf(next) + LIBRARY.drop(1) }
        val usage = inCard("subscription-usage", "a")
        val visible = usage.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        val accessibility = usage.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
        assertTrue(visible, visible.contains("10.0 KB") && visible.contains("/ 16.0 KB"))
        assertTrue(accessibility.contains("6.0 KB / 16.0 KB"))
    }

    @Test fun cachedCalendarDateFollowsLocaleAndSurvivesAnExpiryStateChange() {
        fun expected(selected: WeaveLanguage): String =
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.forLanguageTag(selected.localeTag))
                .format(java.util.Date(LIB_NOW + 3 * LIB_DAY))
        start()
        inCard("subscription-expiry", "d").assertTextContains(expected(WeaveLanguage.ENGLISH), substring = true)
        compose.runOnIdle { now.value = LIB_NOW + 4 * LIB_DAY; language.value = WeaveLanguage.GERMAN }
        inCard("subscription-expiry", "d").assertTextContains(expected(WeaveLanguage.GERMAN), substring = true)
    }

    @Test fun oneListClockDrivesEveryCardExpiry() {
        start()
        inCard("subscription-expiry", "d").assertTextContains(en("即将到期"), substring = true)
        compose.runOnIdle { now.value = LIB_NOW + 4 * LIB_DAY }
        inCard("subscription-expiry", "d").assertTextContains(en("已到期"), substring = true)
    }

    @Test fun narrowLargeTypeStaysBoundedInEverySupportedLocale() {
        widthDp = 320
        fontScale = 2f
        refresh.value = SubscriptionRefreshState(total = 2, completed = 1, failed = 1, message = "Fixture: one update failed",
            results = listOf(result("d", "Delta Expiry", false)))
        start()
        WeaveLanguage.entries.forEach { lang ->
            compose.runOnIdle { language.value = lang }
            top()
            val box = tag("harness").fetchSemanticsNode().boundsInRoot
            fun within(t: String, outer: Rect, vertical: Boolean = false): Rect {
                val b = tag(t).fetchSemanticsNode().boundsInRoot
                assertTrue("$lang $t $b outside $outer", b.left >= outer.left - 1f && b.right <= outer.right + 1f &&
                    (!vertical || (b.top >= outer.top - 1f && b.bottom <= outer.bottom + 1f)))
                return b
            }
            val retry = within("subscription-retry-failed", box)
            assertTrue("$lang retry target", retry.height >= 47f * density)
            scrollTo("subscription-search")
            within("subscription-search", box)
            listOf("a" to "Alpha Cloud", "d" to "Delta Expiry").forEach { (id, name) ->
                scrollTo("subscription-card-$id")
                val refreshTag = "subscription-refresh-$id"
                tag(refreshTag).performScrollTo().assertIsDisplayed()
                val button = within(refreshTag, within("subscription-card-$id", box), vertical = true)
                assertTrue("$lang refresh target", button.width >= 47f * density && button.height >= 47f * density)
                val expiryTag = "subscription-expiry-$id"
                tag(expiryTag).performScrollTo().assertIsDisplayed()
                within(expiryTag, within("subscription-card-$id", box), vertical = true)
                compose.onNodeWithText(name, useUnmergedTree = true).assertExists()
            }
        }
    }
}
