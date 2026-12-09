package io.weave.client.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.weave.client.subscription.ExactNodeReview
import org.junit.Rule
import org.junit.Test

class ExactReviewFilterDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun twoDuplicateOriginsFilterWithoutWaitingEvenAfterScanningFourThousandNodes() {
        val alpha = ExactNodeReview.Origin("s1", "First", "A")
        val beta = ExactNodeReview.Origin("s2", "Second", "B",
            ExactNodeReview.TagIdentity("b", "test", "initial", "Physics", 1L))
        val report = ExactNodeReview.Report(listOf(listOf(alpha, beta)), examined = 4_000, skipped = 0, truncated = false)
        val term = mutableStateOf("")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val filtered = rememberExactReviewFilter(report, term.value)
            Text(if (filtered == null) "Pending" else if (filtered.isEmpty()) "No matches" else "Found duplicate")
        }
        compose.onNodeWithText("Found duplicate").assertExists()
        compose.runOnIdle { term.value = "physics" }
        // Forty-eight virtual milliseconds leave the entire 90ms large-report debounce pending.
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithText("Found duplicate").assertExists()
        compose.onNodeWithText("Pending").assertDoesNotExist()
    }
}
