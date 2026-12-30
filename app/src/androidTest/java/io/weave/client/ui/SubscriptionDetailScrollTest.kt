package io.weave.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.subscription.NodeDetails
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.hasTestTag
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

    @Test fun selectedSourceCadenceShowsEligibilityWithoutPromisingADispatch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val value = mutableStateOf(io.weave.client.subscription.SourceCadenceEvidence(
            7, io.weave.client.subscription.SourceCadenceEligibility.WAITING, true))
        compose.setContent { WeaveTheme { Column { SourceCadenceEvidenceSummary(value.value) } } }
        compose.onNodeWithTag("cadence-effective").assertTextContains(context.getString(R.string.cadence_evidence_interval, 7))
        compose.onNodeWithTag("cadence-status").assertTextContains(context.getString(R.string.cadence_evidence_waiting))
        compose.onNodeWithTag("cadence-conditions").assertTextContains(context.getString(R.string.cadence_evidence_unmetered))
        compose.runOnIdle { value.value = io.weave.client.subscription.SourceCadenceEvidence(
            7, io.weave.client.subscription.SourceCadenceEligibility.DUE, false) }
        compose.onNodeWithTag("cadence-status").assertTextContains(context.getString(R.string.cadence_evidence_due))
        compose.onNodeWithTag("cadence-conditions").assertTextContains(context.getString(R.string.cadence_evidence_conditions))
        compose.runOnIdle { value.value = io.weave.client.subscription.SourceCadenceEvidence(
            0, io.weave.client.subscription.SourceCadenceEligibility.GLOBAL_OFF, false) }
        compose.onNodeWithTag("cadence-effective").assertDoesNotExist()
        compose.onNodeWithTag("cadence-conditions").assertDoesNotExist()
        compose.onNodeWithTag("cadence-status").assertTextContains(context.getString(R.string.cadence_evidence_global_off))
    }

    private fun menu(row: String) {
        compose.onNodeWithTag("subscription-menu").performClick()
        compose.onNodeWithText(row).performScrollTo().performClick()
    }

    @Test fun compactNodeActionsPreserveAllCallbacksAndDisabledUdpAtLargeFont() {
        val taps = mutableListOf<String>()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val node = ProxyNode("a", "Fixture A", "", "fixture", "http", null)
        compose.setContent {
            WeaveTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                    LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        NodeFacts(node, NodeDetails("TCP", null, false), null)
                        NodeActions(node.id, false, true, true, { taps += "rename" }, { taps += "hide" },
                            { taps += "share" }, { taps += "copy" })
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("UDP " + context.getString(R.string.library_disabled), substring = true)
            .assertExists()
        for (tag in listOf("node-rename", "node-hide", "node-share", "copy-node-a")) {
            val button = compose.onNodeWithTag(tag).performScrollTo()
            compose.waitUntil(5_000) { button.isDisplayed() }
            button.assertHasClickAction().performClick()
        }
        compose.onNodeWithTag("copy-node-a").assert(hasContentDescription(context.getString(R.string.node_copy_here)))
        compose.runOnIdle { assertEquals(listOf("rename", "hide", "share", "copy"), taps) }
    }

    @Test fun subscriptionDetailShowsSavedUpdateTimeAndUnknownWhenAbsent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val at = 1_700_000_000_000L
        var source by androidx.compose.runtime.mutableStateOf(Subscription("fixture", "Test source", 0,
            updatedAtMillis = at, remote = true))
        compose.setContent { StillKeyboard { WeaveTheme {
            SubscriptionManagerDialog(source, emptyList(), SubscriptionEditorState(), SubscriptionHealthState(), true,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {})
        } } }
        val title = context.getString(R.string.library_last_updated)
        val unknown = context.getString(R.string.library_unknown)
        val detail = compose.onNodeWithTag("subscription-detail-list")
        detail.performScrollToNode(hasText(title))
        compose.onNode(hasText(title) and hasText(unknown)).assertDoesNotExist()
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.runOnIdle { source = source.copy(updatedAtMillis = null) }
        detail.performScrollToNode(hasText(title))
        compose.onNode(hasText(title) and hasText(unknown)).assertExists()
    }

    @Test fun hiddenRowsRemainReachableAndAliasesMatchOriginalNames() {
        val nodes = listOf(
            ProxyNode("visible", "Tokyo 2x", "", "fixture", "http", null, alias = "Office"),
            ProxyNode("hidden", "Reserved", "", "fixture", "ss", null, hidden = true, individuallyHidden = true),
        )
        compose.setContent { StillKeyboard { WeaveTheme {
            SubscriptionManagerDialog(Subscription("fixture", "Test source", 2, hiddenCount = 1), nodes,
                SubscriptionEditorState(), SubscriptionHealthState(), true,
                {}, {}, {}, { _, _ -> }, { _, _ -> }, 0, false, {})
        } } }
        val list = compose.onNodeWithTag("subscription-detail-list")
        for (term in listOf("Tokyo", "office")) {
            list.performScrollToNode(hasTestTag("subscription-node-search"))
            compose.onNodeWithTag("subscription-node-search").performTextReplacement(term)
            assertReachable("Office")
        }
        list.performScrollToNode(hasTestTag("subscription-hidden-count"))
        compose.waitUntil(5_000) { compose.onNodeWithTag("subscription-hidden-count").isDisplayed() }
        compose.onNodeWithTag("subscription-hidden-count").performClick()
        assertReachable("Reserved")
        compose.onNodeWithTag("subscription-probe").assertIsNotEnabled()
        compose.onNodeWithText("Office").assertDoesNotExist()
        compose.onNodeWithText("Reserved").performClick()
        compose.onNodeWithTag("node-detail").assertExists()
        compose.onNodeWithTag("probe-history-hidden").performScrollTo().assertIsDisplayed()
    }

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
        list.performScrollToNode(hasTestTag("subscription-node-search"))
        val field = compose.onNodeWithTag("subscription-node-search")
        field.performTextReplacement("#3 · tokyo")
        assertReachable("#3 · Tokyo")
        compose.onNodeWithText("#2 · Tokyo").assertDoesNotExist()
        list.performScrollToNode(hasTestTag("subscription-node-search"))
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
        menu("订阅名称")
        val name = compose.onNodeWithTag("subscription-name")
        name.performTextReplacement("Draft")
        val list = compose.onNodeWithTag("subscription-detail-list")
        list.performScrollToIndex(0)
        compose.onNodeWithTag("subscription-nodes-loading").assertExists()
        compose.onNodeWithText("没有匹配的节点").assertDoesNotExist()
        compose.runOnIdle { pending.value = false }
        name.assertTextContains("Draft")
        compose.onNodeWithText("取消").performClick()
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
        menu("删除订阅")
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
        menu("订阅名称")
        val name = compose.onNodeWithTag("subscription-name")
        val save = compose.onNodeWithText("保存名称")
        name.performTextReplacement("   ")
        save.assertIsNotEnabled()
        name.performTextReplacement("New name")
        compose.runOnIdle { state.value = state.value.copy(revision = 1L) }
        name.assertTextContains("New name")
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
        fun address(replace: String? = null, action: String) {
            compose.onNodeWithTag("subscription-menu").performClick()
            compose.onNodeWithTag("subscription-source").performScrollTo().performClick()
            replace?.let { compose.onNodeWithText("HTTPS 订阅地址").performTextReplacement(it) }
            compose.onNodeWithText(action).performClick()
        }
        address(draft, "取消")
        menu("订阅名称")
        compose.onNodeWithTag("subscription-name").performTextReplacement("Renamed")
        compose.onNodeWithText("保存名称").performClick()

        fun preview() = address(action = "更新远程订阅")
        preview()
        compose.runOnIdle { assertEquals(listOf(draft), previews) }
        compose.runOnIdle {
            state.value = state.value.copy(editor = state.value.editor!!.copy(sourceUrl = replacement),
                revision = state.value.revision + 1)
        }
        preview()
        compose.runOnIdle { assertEquals(listOf(draft, replacement), previews) }

        address("https://discard.example.test/config", "取消")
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
        compose.onNodeWithTag("subscription-menu").assertIsDisplayed()
        list.performScrollToNode(hasTestTag("subscription-node-search"))
        compose.onNodeWithTag("subscription-node-search").performTextReplacement("no-match")
        list.performScrollToNode(hasText("没有匹配的节点"))
        compose.onNodeWithText("没有匹配的节点").assertIsDisplayed()
    }
}
