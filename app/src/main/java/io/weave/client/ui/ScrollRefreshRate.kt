package io.weave.client.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.preferredFrameRate

/**
 * Vote for a high refresh rate during drag and fling, without pinning the display mode.
 * Scoped via [composed] so reading [ScrollableState.isScrollInProgress] does not recompose
 * the caller's entire screen on every scroll start and stop.
 */
internal fun Modifier.weaveScrollRefreshRate(state: ScrollableState): Modifier = composed {
    if (state.isScrollInProgress) preferredFrameRate(FrameRateCategory.High) else Modifier
}
