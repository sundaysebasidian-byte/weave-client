package io.weave.client.ui

import android.content.Intent
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import io.weave.client.MainActivity
import org.junit.Rule
import org.junit.Test

class StyledShareIntegrationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun styledTextSharedFromAnotherAppOpensTheSourceConfirmation() {
        val text = SpannableString("https://example.invalid/profile#Fixture").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(30_000) {
                runCatching { compose.onNodeWithTag("navigation-tab-HOME").assertIsDisplayed() }.isSuccess
            }
            lateinit var launcherIntent: Intent
            scenario.onActivity { activity -> launcherIntent = activity.intent }
            try {
                scenario.onActivity { activity ->
                    activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                        action = Intent.ACTION_SEND
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text as CharSequence)
                    })
                }
                // The distinct suggested name leaves the host unique to the confirmation's source row.
                compose.waitUntil(30_000) {
                    runCatching { compose.onNodeWithText("example.invalid").assertIsDisplayed() }.isSuccess
                }
            } finally {
                // The app discarded the share. Restore only the clean launcher intent so
                // ActivityScenario can match the final lifecycle events during close().
                scenario.onActivity { it.intent = launcherIntent }
            }
        }
    }
}
