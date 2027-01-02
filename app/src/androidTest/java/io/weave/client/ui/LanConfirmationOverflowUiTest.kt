package io.weave.client.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The real receiver dialog must not submit an overlong pasted proof. Synthetic callbacks only. */
class LanConfirmationOverflowUiTest {
    // Keep the actual failing UI stage observable through the privacy-limited
    // managed transcript, which intentionally records exception type only.
    private class InitialImportStateFailure(cause: Throwable) : AssertionError(cause)
    private class OverflowInputWitnessFailure(cause: Throwable) : AssertionError(cause)
    private class OverflowSubmissionGateFailure(cause: Throwable) : AssertionError(cause)
    private class CorrectedInputWitnessFailure(cause: Throwable) : AssertionError(cause)
    private class CorrectedSubmissionFailure(cause: Throwable) : AssertionError(cause)

    private fun awaitCodeLength(length: Int) {
        // The visible, product-rendered supporting counter is an actual draft
        // witness; a disabled button alone could mean text was never delivered.
        scrollToTag("lan-transfer-code-input")
        compose.waitUntil(timeoutMillis = 30_000) {
            compose.onAllNodesWithText("$length/6", useUnmergedTree = true)
                .fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("$length/6", useUnmergedTree = true).assertExists()
    }
    @get:Rule val compose = createComposeRule()

    private fun scrollToTag(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("lan-transfer-list", useUnmergedTree = true)
            .performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
    }

    @Test fun overlongConfirmationDisablesImportAndCorrectionSubmitsExactlySixDigits() {
        val imports = mutableListOf<Triple<String, String, Long>>()
        val state = LanTransferState(pendingLink = "weave://lan/incoming-fixture", pendingLinkRevision = 1L)
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    LanTransferDialog(state, emptyList(), {}, { fail("No export") }, { fail("No stop") },
                        { link, code, seq -> imports += Triple(link, code, seq) }, {})
                }
            }
        }
        try {
            awaitCodeLength(0)
            scrollToTag("lan-transfer-import").assertIsNotEnabled()
            compose.runOnIdle { assertTrue(imports.isEmpty()) }
        } catch (failure: AssertionError) { throw InitialImportStateFailure(failure) }
        catch (failure: Exception) { throw InitialImportStateFailure(failure) }

        try {
            // One actual whole-field replacement models a paste as one edit,
            // rather than a sequence of host-dependent input events.
            scrollToTag("lan-transfer-code-input").performTextReplacement("1234567")
            awaitCodeLength(7)
        } catch (failure: AssertionError) { throw OverflowInputWitnessFailure(failure) }
        catch (failure: Exception) { throw OverflowInputWitnessFailure(failure) }
        try {
            scrollToTag("lan-transfer-import").assertIsNotEnabled()
            compose.runOnIdle { assertTrue(imports.isEmpty()) }
        } catch (failure: AssertionError) { throw OverflowSubmissionGateFailure(failure) }
        catch (failure: Exception) { throw OverflowSubmissionGateFailure(failure) }

        try {
            scrollToTag("lan-transfer-code-input").performTextReplacement("123456")
            awaitCodeLength(6)
            compose.runOnIdle { assertTrue(imports.isEmpty()) }
        } catch (failure: AssertionError) { throw CorrectedInputWitnessFailure(failure) }
        catch (failure: Exception) { throw CorrectedInputWitnessFailure(failure) }
        try {
            scrollToTag("lan-transfer-import").assertIsDisplayed().assertIsEnabled().performClick()
            compose.runOnIdle {
                assertEquals(listOf(Triple("weave://lan/incoming-fixture", "123456", 1L)), imports)
            }
        } catch (failure: AssertionError) { throw CorrectedSubmissionFailure(failure) }
        catch (failure: Exception) { throw CorrectedSubmissionFailure(failure) }
    }
}
