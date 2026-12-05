package io.weave.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
import io.weave.client.ui.theme.WeaveTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** A fake result source; no connection, Android permission change or real provider is used. */
class CustomGroupRecommendationOwnershipUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun publishedRatingsBelongOnlyToTheCurrentSetup() {
        val first = CustomProxyGroup(name = "Original", members = listOf(NodeRef("fixture", "a")),
            entry = NodeRef("fixture", "b"))
        var groups by mutableStateOf(listOf(first))
        var epoch by mutableStateOf("current")
        val runtime = MutableStateFlow(VpnRuntimeSnapshot(state = ConnectionState.CONNECTED, revision = 7))
        var answer = CompletableDeferred<ChainRating?>()
        var callCount = 0
        compose.setContent {
            WeaveTheme {
                CustomGroupsScreen(groups = groups, subscriptions = emptyList(), nodes = emptyList(),
                    profileEpoch = epoch, onSave = { _, _, _ -> error("no saves") },
                    onDelete = { _, _ -> error("no deletes") }, onDismiss = {},
                    runtimeSnapshots = runtime, runRecommendation = { _, _ ->
                        callCount++
                        answer.await()
                    })
            }
        }
        fun countLine(marker: String, expected: Int) {
            assertEquals(marker, expected, compose.onAllNodesWithText(marker, substring = true).fetchSemanticsNodes().size)
        }
        val invalidate = listOf<() -> Unit>(
            { epoch = "restored" },
            { groups = listOf(first.copy(name = "Current")) },
            { runtime.value = runtime.value.copy(revision = 19) },
            { runtime.value = runtime.value.copy(state = ConnectionState.ERROR) },
        )
        for ((index, change) in invalidate.withIndex()) {
            compose.runOnIdle {
                runtime.value = VpnRuntimeSnapshot(state = ConnectionState.CONNECTED, revision = 7)
                groups = listOf(first); epoch = "current"; answer = CompletableDeferred()
            }
            val delayMarker = 412 + index
            compose.onNodeWithText("当前网络推荐").performClick()
            compose.runOnIdle {
                assertEquals(index + 1, callCount)
                answer.complete(ChainRating(first, delayMarker.toLong(), 0))
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("$delayMarker ms", substring = true).fetchSemanticsNodes().size == 1 }
            countLine("$delayMarker ms", 1)
            compose.runOnIdle(change)
            countLine("$delayMarker ms", 0)
        }
    }

    @Test fun lateResultCannotCrossAProfileReplacement() {
        val group = CustomProxyGroup(name = "Only group", members = listOf(NodeRef("fixture", "a")),
            entry = NodeRef("fixture", "b"))
        var epoch by mutableStateOf("before")
        val result = CompletableDeferred<ChainRating?>()
        var calls = 0
        val runtime = MutableStateFlow(VpnRuntimeSnapshot(state = ConnectionState.CONNECTED, revision = 7))
        compose.setContent {
            WeaveTheme {
                CustomGroupsScreen(groups = listOf(group), nodes = emptyList(), subscriptions = emptyList(),
                    profileEpoch = epoch, onSave = { _, _, _ -> error("no saves") },
                    onDelete = { _, _ -> error("no deletes") }, onDismiss = {},
                    runtimeSnapshots = runtime, runRecommendation = { _, _ ->
                        calls++
                        // Deliberately return after the original effect was retired.
                        withContext(NonCancellable) { result.await() }
                    })
            }
        }
        try {
            compose.onNodeWithText("当前网络推荐").performClick()
            compose.runOnIdle { assertEquals(1, calls); epoch = "after" }
            compose.onNodeWithText("当前网络推荐").assertIsEnabled()
        } finally {
            result.complete(ChainRating(group, 515, 0))
        }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("515 ms", substring = true).fetchSemanticsNodes().size)
    }
}
