package io.weave.client.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.State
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

/** Raw dock scrubbing moves pages via dispatchRawDelta, which does not set isScrollInProgress. */
internal fun Modifier.weaveDockRefreshRate(dragging: State<Boolean>): Modifier = composed {
    if (dragging.value) preferredFrameRate(FrameRateCategory.High) else Modifier
}
