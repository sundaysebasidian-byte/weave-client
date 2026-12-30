package io.weave.client.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import io.weave.client.domain.Subscription
import io.weave.client.ui.theme.WeaveTheme
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class QuotaCycleDraftUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cycleDayDraftSurvivesRecreationWithoutChangingSavedDay() {
        val restoration = StateRestorationTester(compose)
        val reads = AtomicInteger()
        val provider = Subscription("fixture", "Fixture", 1, remote = true)
        val writes = AtomicInteger()
        restoration.setContent {
            WeaveTheme {
                QuotaBoard(listOf(provider), refresh = { error("Unexpected refresh") },
                    readCycleDay = { reads.incrementAndGet(); 12 },
                    writeCycleDay = { _, _ -> writes.incrementAndGet() }) {}
            }
        }
        val day = compose.onNodeWithTag("quota-cycle-day-fixture")
        fun value() = day.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        compose.waitUntil(5_000) { reads.get() == 1 }
        compose.onNodeWithTag("quota-cycle-open-fixture").performClick()
        day.assertIsEnabled()
        assertEquals("12", value())
        day.performTextReplacement("23")
        assertEquals("23", value())
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { reads.get() == 2 }
        day.assertIsEnabled()
        assertEquals("23", value())
        assertEquals(0, writes.get())
    }

    @Test fun pendingCycleSaveStaysOwnedAfterRowLeavesAndReenters() {
        val providers = List(24) { Subscription("fixture-$it", "Fixture $it", 1, remote = true) }
        val writes = AtomicInteger()
        val stored = AtomicInteger(12)
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        // No keyboard: on a small screen it would cover the save button.
        compose.setContent { StillKeyboard {
            WeaveTheme {
                QuotaBoard(providers, refresh = { error("Unexpected refresh") },
                    readCycleDay = { if (it == "fixture-0") stored.get() else 8 },
                    writeCycleDay = { id, value ->
                        assertEquals("fixture-0", id)
                        writes.incrementAndGet()
                        entered.complete(Unit)
                        finish.await()
                        stored.set(value)
                    }) {}
            }
        } }
        val list = compose.onNodeWithTag("quota-board-list")
        val day = compose.onNodeWithTag("quota-cycle-day-fixture-0")
        val save = compose.onNodeWithTag("quota-cycle-save-fixture-0")
        fun value() = day.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        val open = compose.onNodeWithTag("quota-cycle-open-fixture-0")
        fun dismiss() {
            // The sheet's own action: a Back key depends on which window has focus.
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
                .performSemanticsAction(SemanticsActions.Dismiss)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("quota-cycle-day-fixture-0").fetchSemanticsNodes().isEmpty() }
        }
        open.performClick()
        day.assertIsEnabled()
        day.performTextReplacement("23")
        try {
            save.performClick()
            compose.waitUntil(5_000) { entered.isCompleted }
            dismiss()
            list.performScrollToIndex(23)
            open.assertDoesNotExist()
            list.performScrollToIndex(0)
            open.performClick()
            day.assertIsNotEnabled()
            assertEquals("23", value())
            assertEquals(12, stored.get())
        } finally {
            finish.complete(Unit)
        }
        day.assertIsEnabled()
        assertEquals("23", value())
        save.assertIsNotEnabled()
        assertEquals(23, stored.get())
        assertEquals(1, writes.get())
    }
}
