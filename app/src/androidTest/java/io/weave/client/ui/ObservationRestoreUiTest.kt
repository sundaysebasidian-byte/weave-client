package io.weave.client.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.weave.client.core.diagnostics.CoreConnectionsSnapshot
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ObservationRestoreUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun missingUploadTotalIsNotZeroAndPausedConnectionsDoNotRestartAfterRecreation() {
        val reads = AtomicInteger()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme { ConnectionsScreen({}, {
                    reads.incrementAndGet()
                    CoreConnectionsSnapshot(emptyList(), null, 0)
                }, { false }, { false }) }
            }
        }
        compose.onNodeWithText("↑ — · ↓ 0 B", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("暂停").performClick()
        val count = reads.get()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("继续").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals(count, reads.get())
    }

    @Test fun logFailureIsNotRestoredAsAUserPause() {
        val starts = AtomicInteger()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme { LogsScreen({}) { _, _ ->
                    if (starts.incrementAndGet() == 1) throw java.io.IOException("synthetic stream failure")
                    awaitCancellation()
                } }
            }
        }
        compose.waitUntil { starts.get() >= 1 }
        compose.onNodeWithText("重试").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil { starts.get() == 2 }
        compose.onNodeWithContentDescription("暂停").assertIsDisplayed()
        compose.onNodeWithText("日志已暂停").assertDoesNotExist()
    }

    @Test fun pausedLogCollectionDoesNotStartAgainAfterRecreation() {
        val starts = AtomicInteger()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme { LogsScreen({}) { _, _ -> starts.incrementAndGet(); awaitCancellation() } }
            }
        }
        compose.waitUntil { starts.get() > 0 }
        compose.onNodeWithContentDescription("暂停").performClick()
        val count = starts.get()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("继续").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals(count, starts.get())
    }
}
