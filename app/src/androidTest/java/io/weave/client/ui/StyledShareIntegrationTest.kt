package io.weave.client.ui

import android.content.Intent
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.weave.client.MainActivity
import org.junit.Rule
import org.junit.Test

class StyledShareIntegrationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun styledTextSharedFromAnotherAppOpensTheSourceConfirmation() {
        val text = SpannableString("https://example.invalid/profile").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val intent = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
            .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text as CharSequence)
        ActivityScenario.launch<MainActivity>(intent).use {
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("example.invalid").fetchSemanticsNodes().isNotEmpty()
            }
            // Close the activity without confirming the share or contacting a provider.
        }
    }
}
