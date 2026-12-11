package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Shows one short, already localized status line in the Weave snackbar style. */
internal fun interface WeaveNotice {
    fun show(message: String)
}

/**
 * The notice target for the current window. Outside a [DialogNoticeHost] it is the main
 * screen's snackbar; a dialog window covers that one, so dialogs host their own.
 */
internal val LocalDialogNotice = staticCompositionLocalOf<WeaveNotice> {
    WeaveNotice { message -> StatusBus.post(message) }
}

@Stable
internal class DialogNoticeState internal constructor(
    internal val host: SnackbarHostState,
    private val scope: CoroutineScope,
) : WeaveNotice {
    override fun show(message: String) {
        scope.launch {
            // A repeated tap replaces the visible line instead of queueing behind it.
            host.currentSnackbarData?.dismiss()
            host.showSnackbar(message)
        }
    }
}

@Composable
internal fun rememberDialogNotice(): DialogNoticeState {
    val scope = rememberCoroutineScope()
    return remember(scope) { DialogNoticeState(SnackbarHostState(), scope) }
}

/**
 * Wraps content that lives in its own window (a dialog or a full-screen tool screen) so that
 * notices raised inside it appear on top of it, aligned to its bottom edge.
 */
@Composable
internal fun DialogNoticeHost(
    state: DialogNoticeState = rememberDialogNotice(),
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier) {
        CompositionLocalProvider(LocalDialogNotice provides state) {
            content()
        }
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomCenter) {
            // Unbounded so a short dialog body does not grow while the snackbar is visible;
            // the snackbar overlaps the content above instead.
            Box(Modifier.wrapContentHeight(align = Alignment.Bottom, unbounded = true)) {
                WeaveSnackbarHost(state.host)
            }
        }
    }
}
