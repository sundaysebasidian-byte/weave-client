package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import kotlinx.coroutines.awaitCancellation

/**
 * Fields still take focus and text, but no keyboard slides in and moves the next button while a
 * test is pressing it. Only for tests about what a form does, not about how it makes room.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun StillKeyboard(content: @Composable () -> Unit) =
    InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }, content = content)
