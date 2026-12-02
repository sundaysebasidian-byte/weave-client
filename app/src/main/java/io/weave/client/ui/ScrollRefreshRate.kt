package io.weave.client.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.preferredFrameRate

/** Vote for a high refresh rate during drag and fling, without pinning the display mode. */
@Composable
internal fun Modifier.weaveScrollRefreshRate(state: ScrollableState): Modifier =
    if (state.isScrollInProgress) preferredFrameRate(FrameRateCategory.High) else this
