package io.weave.client.ui

import androidx.compose.ui.test.performClick
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

/** Checks the real form without starting a picker or touching a profile. */
class BackupPassphraseUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun exportComparesTheEntirePastedPassphrases() {
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE) {
                WeaveTheme {
                    BackupScreen(BackupState(), onExport = { _, _ -> error("Unexpected export") },
                        onRead = { _, _ -> error("Unexpected import") },
                        onConfirmRestore = { error("Unexpected restore") }, onDismiss = {})
                }
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        val export = compose.onNodeWithText("导出备份")
        compose.onNodeWithTag("backup-legacy-password-read").assertDoesNotExist()
        val prefix = "a".repeat(127) + "🌙"
        fields[0].performTextReplacement(prefix + "a")
        fields[1].performTextReplacement(prefix + "b")
        export.assertIsNotEnabled()
        compose.onNodeWithTag("backup-way-RESTORE").performClick()
        compose.onNodeWithTag("backup-legacy-password-read").assertIsEnabled()
        compose.onNodeWithTag("backup-way-EXPORT").performClick()
        fields[1].performTextReplacement(prefix + "a")
        export.assertIsEnabled()
    }
}
