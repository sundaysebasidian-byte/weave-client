package io.weave.client.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionQuota
import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Renders the production Subscriptions screen with local fixtures; never fetches anything. */
class SubscriptionsScreenUiTest {
    @get:Rule val compose = createComposeRule()

    private val now = 1_795_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val gb = 1L shl 30
    private val subscriptions = listOf(
        Subscription("a", "示例订阅", 12, SubscriptionQuota(38 * gb, 200 * gb, now + 48 * day), now - 2 * 60 * 60 * 1000, remote = true),
        Subscription("b", "备用订阅", 6, SubscriptionQuota(200 * gb, 200 * gb, now - 3 * day), now - 3 * day, remote = true),
        Subscription("c", "家里", 4, null, now - 60 * 60 * 1000),
    )

    @Test fun addTilesOpenEachSourceAndFailuresOfferRetry() {
        val refresh = mutableStateOf(SubscriptionRefreshState())
        val added = mutableListOf<SubscriptionSourceKind>()
        val refreshed = mutableListOf<String>()
        val root = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(root.getExternalFilesDir(null), "qa/subscriptions").apply { mkdirs() }
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    Surface(Modifier.fillMaxSize().testTag("qa-viewport")) {
                        SubscriptionsScreen(
                            subscriptions = subscriptions,
                            migrationClients = emptyList(),
                            onAdd = {},
                            onMigrate = {},
                            onTransfer = {},
                            refreshState = refresh.value,
                            onRefresh = {},
                            onSubscriptionClick = {},
                            contentPadding = PaddingValues(0.dp),
                            onRefreshSubscription = { refreshed += it },
                            nowMillis = now,
                            onAddFrom = { added += it },
                        )
                    }
                }
            }
        }
        fun capture(name: String) = File(output, "$name.png").outputStream().use {
            compose.onNodeWithTag("qa-viewport").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }

        compose.onNodeWithTag("subscription-card-a").assertIsDisplayed()
        compose.onNodeWithText("已到期").assertIsDisplayed()
        capture("subscriptions")

        compose.runOnIdle {
            refresh.value = SubscriptionRefreshState(results = listOf(
                SubscriptionRefreshResult("a", "示例订阅", succeeded = true),
                SubscriptionRefreshResult("a", "示例订阅", succeeded = false),
            ))
        }
        compose.onNodeWithText("更新失败").assertIsDisplayed()
        compose.onNodeWithTag("subscription-retry-a").performClick()
        assertEquals(listOf("a"), refreshed)
        capture("subscriptions-failed")

        compose.runOnIdle {
            refresh.value = SubscriptionRefreshState(results = listOf(
                SubscriptionRefreshResult("a", "示例订阅", succeeded = false),
                SubscriptionRefreshResult("a", "示例订阅", succeeded = false, reviewRequired = true),
            ))
        }
        compose.onNodeWithText("需确认更新").assertIsDisplayed()
        compose.onNodeWithTag("subscription-retry-a").assertDoesNotExist()

        val actions = listOf(SubscriptionSourceKind.REMOTE, SubscriptionSourceKind.LOCAL_FILE, SubscriptionSourceKind.QR_CODE)
        actions.forEach { kind ->
            compose.onNodeWithTag("subscription-list").performScrollToNode(hasTestTag("subscription-add"))
            compose.onNodeWithTag("subscription-add").performClick()
            compose.onNodeWithTag("subscription-add-${kind.name}").performClick()
        }
        assertEquals(actions, added)
        capture("subscriptions-add")
    }

    @Test fun localOnlyLibraryHasNoRefreshGestureAndRelocalizesWithoutMutatingNames() {
        val catalog = mutableStateOf(listOf(
            Subscription("local", "自动", 1, updatedAtMillis = now - 60_000, remote = false),
        ))
        val language = mutableStateOf(WeaveLanguage.GERMAN)
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides language.value) {
                WeaveTheme {
                    SubscriptionsScreen(
                        subscriptions = catalog.value, migrationClients = emptyList(), onAdd = {},
                        onMigrate = {}, onTransfer = {}, refreshState = SubscriptionRefreshState(),
                        onRefresh = {}, onSubscriptionClick = {}, contentPadding = PaddingValues(0.dp),
                        nowMillis = now,
                    )
                }
            }
        }
        compose.onNodeWithTag("subscription-pull-refresh").assertDoesNotExist()
        compose.onNodeWithTag("subscription-search").assertDoesNotExist()
        compose.onNodeWithTag("subscription-add").assertIsDisplayed()
        compose.onNodeWithTag("subscription-card-local").assertTextContains("自动")
        compose.runOnIdle { language.value = WeaveLanguage.ENGLISH }
        compose.onNodeWithTag("subscription-card-local")
            .assertTextContains("自动").assertTextContains("1 node · Updated 1 min ago")
        compose.runOnIdle { catalog.value = catalog.value + subscriptions.first() }
        compose.onNodeWithTag("subscription-pull-refresh").assertIsDisplayed()
    }
    @Test fun largeLibraryRetainsItsUnfilteredAnchorAndRemovesSupersededChoices() {
        val old = Subscription("old", "Previously visible", 2, remote = true)
        val superseded = Subscription("middle", "Abandoned result", 5, remote = true)
        val selected = Subscription("new-remote", "Latest remote", 147, remote = true)
        val local = Subscription("new-local", "Latest local", 95, remote = false)
        val initial = List(508) { Subscription("bulk-$it", "Fixture $it", 1) } +
            listOf(old, superseded, selected, local)
        val catalog = mutableStateOf(initial)
        val opened = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    Surface(Modifier.fillMaxSize()) {
                        SubscriptionsScreen(
                            subscriptions = catalog.value,
                            migrationClients = emptyList(),
                            onAdd = {},
                            onMigrate = {},
                            onTransfer = {},
                            refreshState = SubscriptionRefreshState(),
                            onRefresh = {},
                            onSubscriptionClick = { opened += it },
                            contentPadding = PaddingValues(0.dp),
                            nowMillis = now,
                        )
                    }
                }
            }
        }
        val list = compose.onNodeWithTag("subscription-list")
        val search = compose.onNodeWithTag("subscription-search")
        val remoteOnly = compose.onNodeWithTag("subscription-filter-REMOTE")
        fun index(id: String) = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](id)

        // Use the same editable-text action as input, without opening an IME in the fixture.
        fun type(value: String) {
            search.performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString(value))) }
        }

        // The edit crosses the 512 threshold without replacing the visible anchor with a spinner.
        list.performScrollToKey("bulk-240")
        compose.onNodeWithTag("subscription-card-bulk-240").assertIsDisplayed()
        compose.runOnIdle { catalog.value = listOf(Subscription("added", "Inserted", 1)) + initial }
        compose.onNodeWithTag("subscription-card-bulk-240").assertIsDisplayed()

        list.performScrollToKey("find")
        type("Previously")
        compose.waitUntil(timeoutMillis = 5_000) { index(old.id) >= 0 }
        list.performScrollToKey("find")

        compose.mainClock.autoAdvance = false
        try {
            type("Abandoned")
            compose.mainClock.advanceTimeBy(32)
            search.assertIsDisplayed()
            remoteOnly.assertIsDisplayed().assertIsEnabled().performClick()
            compose.mainClock.advanceTimeBy(32)
            assertEquals(-1, index(old.id))
            type("Latest")
            compose.mainClock.advanceTimeBy(32)
            search.assertIsDisplayed()
            assertEquals(-1, index(superseded.id))
        } finally {
            compose.mainClock.autoAdvance = true
        }

        compose.waitUntil(timeoutMillis = 5_000) { index(selected.id) >= 0 && index(local.id) < 0 }
        assertEquals(-1, index(old.id))
        assertEquals(-1, index(superseded.id))
        list.performScrollToKey("summary")
        compose.onNodeWithTag("subscription-count", useUnmergedTree = true)
            .assertTextContains("显示 1 / 513 个订阅 · 共 147 个节点", substring = true)
        list.performScrollToKey(selected.id)
        compose.onNodeWithTag("subscription-card-${selected.id}").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(selected.id), opened) }
    }
}
