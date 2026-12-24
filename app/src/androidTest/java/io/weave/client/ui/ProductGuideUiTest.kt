package io.weave.client.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ProductGuideUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun guideOpensTheSelectedTask() {
        var opened = ""
        compose.setContent { WeaveTheme {
            UsageGuideDialog({}, { opened = "connect" }, { opened = "routes" },
                { opened = "privacy" }, { opened = "share" })
        } }
        compose.onNodeWithTag("usage-guide").performScrollToNode(hasText("Weave Share"))
        compose.onNodeWithText("Weave Share").performClick()
        compose.runOnIdle { assertEquals("share", opened) }
    }

    @Test fun guestPairingOpensTheLimitedGrantDraftBeforeCreatingCredentials() {
        compose.setContent { WeaveTheme {
            ShareGrantDialog("192.0.2.1", emptyList(), emptyList(), connected = false, startCreating = true, onDismiss = {})
        } }
        compose.onNodeWithText("保存").assertIsNotEnabled()
        compose.onNodeWithText("二维码").assertDoesNotExist()
    }

    @Test fun disabledShareHasInstructionsAndNoPairingSecrets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { WeaveTheme {
            LanProxySharingDialog(false, "fixture-user" to "fixture-pass", {}, {}, onDismiss = {})
        } }
        compose.onNodeWithTag("share-pair").performClick()
        compose.onNodeWithText(context.getString(R.string.guide_share)).assertExists()
        compose.onNodeWithTag("share-devices").performClick()
        compose.onNodeWithText(context.getString(R.string.share_off)).assertIsDisplayed()
        compose.onNodeWithText("fixture-pass", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("share-pair").performClick()
        compose.onNodeWithText(context.getString(R.string.guide_share)).assertExists()
    }
}
