package io.weave.client.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.EditableSubscription
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses synthetic data only; never starts the VPN or reads stored subscriptions. */
@RunWith(AndroidJUnit4::class)
class SubscriptionDetailScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun distinctProviderNodesWithMatchingCoreLabelsGetStableHints() {
        val nodes = listOf(
            ProxyNode("id-jp", "🇯🇵 Tokyo-01", "", "fixture", "http", null),
            ProxyNode("id-us", "🇺🇸 Tokyo-01", "", "fixture", "http", null),
        )
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Test source", 2), nodes,
                SubscriptionEditorState(), SubscriptionHealthState(), false,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {})
        } }
        for (label in listOf("JP · Tokyo-01", "US · Tokyo-01")) {
            compose.onNodeWithTag("subscription-detail-list").performScrollToNode(hasText(label))
            compose.onNodeWithText(label).assertIsDisplayed()
        }
    }

    /** The keyboard may shorten the list right after a scroll, so scroll again until the row stays visible. */
    private fun assertReachable(label: String) = compose.waitUntil(5_000) {
        compose.onNodeWithTag("subscription-detail-list").performScrollToNode(hasText(label))
        compose.onNodeWithText(label).isDisplayed()
    }

    @Test fun subscriptionSearchFindsDisplayedOrdinalAndRawProtocol() {
        val nodes = List(10) { ProxyNode("id-$it", "Tokyo", "", "fixture", "HTTP", null) }
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Test source", nodes.size), nodes,
                SubscriptionEditorState(), SubscriptionHealthState(), false,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {})
        } }
        val list = compose.onNodeWithTag("subscription-detail-list")
        list.performScrollToNode(hasText("搜索节点或协议"))
        val field = compose.onNodeWithText("搜索节点或协议")
        field.performTextReplacement("#3 · tokyo")
        assertReachable("#3 · Tokyo")
        compose.onNodeWithText("#2 · Tokyo").assertDoesNotExist()
        list.performScrollToNode(hasText("搜索节点或协议"))
        field.performTextReplacement("http")
        assertReachable("#2 · Tokyo")
    }

    @Test fun pendingCatalogKeepsRenameDraftWithoutReportingEmptySearchResults() {
        val pending = mutableStateOf(true)
        val editor = EditableSubscription("fixture", "Original", SubscriptionSourceKind.REMOTE, "https://example.test/fixture")
        val rows = listOf(ProxyNode("id", "Fresh catalog", "", "fixture", "http", null))
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Original", 1), if (pending.value) emptyList() else rows,
                SubscriptionEditorState(editor = editor), SubscriptionHealthState(), false,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {}, nodesPending = pending.value)
        } }
        val name = compose.onNodeWithText("订阅名称")
        name.performTextReplacement("Draft")
        val list = compose.onNodeWithTag("subscription-detail-list")
        list.performScrollToIndex(0)
        compose.onNodeWithTag("subscription-nodes-loading").assertExists()
        compose.onNodeWithText("没有匹配的节点").assertDoesNotExist()
        compose.runOnIdle { pending.value = false }
        name.assertTextContains("Draft")
        list.performScrollToNode(hasText("Fresh catalog"))
        compose.onNodeWithText("Fresh catalog").assertIsDisplayed()
    }

    @Test fun cancellingDeleteReturnsToTheSameNodeInTheDetailList() {
        val nodes = (1..50).map { ProxyNode("id-$it", "end-fixture-$it", "", "fixture", "http", null) }
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Test source", 50), nodes,
                SubscriptionEditorState(), SubscriptionHealthState(), false,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, { error("Cancel must not delete") })
        } }
        val end = compose.onNodeWithText("end-fixture-50")
        compose.onNodeWithTag("subscription-detail-list").performScrollToNode(hasText("end-fixture-50"))
        end.assertIsDisplayed()
        compose.onNodeWithText("删除订阅").performClick()
        compose.onNodeWithText("取消").performClick()
        end.assertIsDisplayed()
    }

    @Test fun newDetailsRevisionKeepsRenameDraftAndRejectsBlankNames() {
        val editor = EditableSubscription("fixture", "Original", SubscriptionSourceKind.REMOTE, "https://example.test/fixture")
        val state = mutableStateOf(SubscriptionEditorState(editor = editor))
        val renamed = mutableListOf<String>()
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Original", 0), emptyList(),
                state.value, SubscriptionHealthState(), false, {}, {}, { renamed += it },
                { _, _ -> }, { _, _ -> }, 0, false, {})
        } }
        val name = compose.onNodeWithText("订阅名称")
        val save = compose.onNodeWithText("保存名称")
        name.performTextReplacement("   ")
        save.assertIsNotEnabled()
        name.performTextReplacement("New name")
        compose.runOnIdle { state.value = state.value.copy(revision = 1L) }
        name.assertTextContains("New name")
        compose.onNodeWithTag("subscription-detail-list").performScrollToNode(hasText("保存名称"))
        save.performClick()
        compose.runOnIdle { assertEquals(listOf("New name"), renamed) }
    }

    @Test fun savingNameKeepsUnsubmittedSourceUrlUntilSourceOrProviderChanges() {
        val fixture = "fixture"
        val original = "https://original.example.test/config"
        val draft = "https://draft.example.test/config"
        val replacement = "https://replacement.example.test/config"
        val provider = mutableStateOf(Subscription(fixture, "Original", 0))
        val editor = EditableSubscription(fixture, "Original", SubscriptionSourceKind.REMOTE, original)
        val state = mutableStateOf(SubscriptionEditorState(editor = editor))
        val previews = mutableListOf<String>()
        compose.setContent { WeaveTheme {
            SubscriptionManagerDialog(provider.value, emptyList(), state.value, SubscriptionHealthState(), false,
                {}, {}, { submitted ->
                    state.value = state.value.copy(editor = state.value.editor!!.copy(name = submitted),
                        revision = state.value.revision + 1)
                }, { _, url -> previews += url }, { _, _ -> }, 0, false, {})
        } }
        val list = compose.onNodeWithTag("subscription-detail-list")
        list.performScrollToNode(hasText("HTTPS 订阅地址"))
        compose.onNodeWithText("HTTPS 订阅地址").performTextReplacement(draft)
        list.performScrollToNode(hasText("订阅名称"))
        compose.onNodeWithText("订阅名称").performTextReplacement("Renamed")
        list.performScrollToNode(hasText("保存名称"))
        compose.onNodeWithText("保存名称").performClick()

        fun preview() {
            list.performScrollToNode(hasText("更新远程订阅"))
            compose.onNodeWithText("更新远程订阅").performClick()
        }
        preview()
        compose.runOnIdle { assertEquals(listOf(draft), previews) }
        compose.runOnIdle {
            state.value = state.value.copy(editor = state.value.editor!!.copy(sourceUrl = replacement),
                revision = state.value.revision + 1)
        }
        preview()
        compose.runOnIdle { assertEquals(listOf(draft, replacement), previews) }

        list.performScrollToNode(hasText("HTTPS 订阅地址"))
        compose.onNodeWithText("HTTPS 订阅地址").performTextReplacement("https://discard.example.test/config")
        compose.runOnIdle {
            provider.value = Subscription("second", "Second", 0)
            // Identical committed address; switching the provider must still discard its draft.
            state.value = SubscriptionEditorState(editor = EditableSubscription(
                "second", "Second", SubscriptionSourceKind.REMOTE, replacement))
        }
        preview()
        compose.runOnIdle { assertEquals(listOf(draft, replacement, replacement), previews) }
    }

    @Test fun fullDetailsAndLongNodeListShareOneScrollViewport() {
        val nodes = (1..200).map {
            ProxyNode("id-$it", "fixture-${it.toString().padStart(3, '0')}", "", "fixture", "http", null)
        }
        compose.setContent {
            val density = LocalDensity.current
            // Large font plus a populated quality matrix previously pushed the 260dp inner
            // node list below the non-scrollable form. Exercise that tall-content case.
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.4f)) {
                WeaveTheme {
                    SubscriptionManagerDialog(
                        subscription = Subscription("fixture", "Scroll fixture", 200),
                        nodes = nodes,
                        state = SubscriptionEditorState(editor = EditableSubscription(
                            "fixture", "Scroll fixture", SubscriptionSourceKind.REMOTE, "https://example.test/fixture",
                        )),
                        health = SubscriptionHealthState(checkedAtMillis = 1L, nodes = nodes.map {
                            NodeHealthSnapshot(it.name, "http", 20, samples = 3, successfulSamples = 3)
                        }),
                        vpnConnected = true,
                        onCheckHealth = {}, onDismiss = {}, onRename = {}, onReplaceRemote = { _, _ -> },
                        onReplaceFile = { _, _ -> }, affectedRouteCount = 0, isDefaultRoute = false, onDelete = {},
                    )
                }
            }
        }
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).assertCountEquals(1)
        val list = compose.onNodeWithTag("subscription-detail-list")
        list.performScrollToNode(hasText("fixture-200"))
        compose.onNodeWithText("fixture-200").assertIsDisplayed()
        compose.onNodeWithText("关闭").assertIsDisplayed()
        compose.onNodeWithText("删除订阅").assertIsDisplayed()
        list.performScrollToIndex(0)
        compose.onNodeWithText("订阅名称").assertIsDisplayed()
        list.performScrollToNode(hasText("搜索节点或协议"))
        compose.onNodeWithText("搜索节点或协议").performTextReplacement("no-match")
        list.performScrollToNode(hasText("没有匹配的节点"))
        compose.onNodeWithText("没有匹配的节点").assertIsDisplayed()
    }
}
