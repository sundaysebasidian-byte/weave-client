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
    @get:Rule val compose = createComposeRule()

    private fun scrollToTag(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("lan-transfer-list", useUnmergedTree = true)
            .performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
    }

    @Test fun overlongConfirmationDisablesImportAndCorrectionSubmitsExactlySixDigits() {
        var imported: Pair<String,String>? = null
        var revision: Long? = null
        val state = LanTransferState(pendingLink = "weave://lan/incoming-fixture", pendingLinkRevision = 1L)
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH) {
                WeaveTheme {
                    LanTransferDialog(state, emptyList(), {}, { fail("No export") }, { fail("No stop") },
                        { link, code, seq -> imported = link to code; revision = seq }, {})
                }
            }
        }
        scrollToTag("lan-transfer-import").assertIsNotEnabled()
        scrollToTag("lan-transfer-code-input").performTextInput("1234567")
        scrollToTag("lan-transfer-import").assertIsNotEnabled()
        compose.runOnIdle { assertNull(imported) }
        scrollToTag("lan-transfer-code-input").performTextReplacement("123456")
        scrollToTag("lan-transfer-import").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals("weave://lan/incoming-fixture" to "123456", imported)
            assertEquals(1L, revision)
        }
    }
}
