package io.weave.client.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

class PolicyPackNoticeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun failedImportShowsItsErrorRatherThanThePreviousSuccess() {
        compose.setContent {
            WeaveTheme {
                PolicyPackDialog(PolicyPackState(message = "Fixture success", error = "Fixture failure"),
                    {}, { _, _ -> }, {}, {})
            }
        }
        compose.onNodeWithText("Fixture failure").assertIsDisplayed()
        compose.onNodeWithText("Fixture success").assertDoesNotExist()
    }
}
