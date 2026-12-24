package io.weave.client.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.MotionEvent
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp

/** On a tablet a tool page opens beside the page it came from, which keeps the rest of the window. */
internal object SidePane {
    private val panes = mutableIntStateOf(0)
    val open: Boolean get() = panes.intValue > 0

    fun opened() { panes.intValue++ }

    fun closed() { panes.intValue = (panes.intValue - 1).coerceAtLeast(0) }
}

/** Width of a side pane, or null where a tool page takes the whole window. */
@Composable
internal fun sidePaneWidth(): Dp? {
    val window = LocalConfiguration.current
    return if (window.screenWidthDp >= 840 && window.screenHeightDp >= 480) (window.screenWidthDp * 0.48f).dp.coerceIn(400.dp, 600.dp) else null
}

/**
 * The part of a pane's window that lies over the page. With [reachPage] touches go on to the page,
 * so another row can be opened without closing the pane first; otherwise a tap closes the pane.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.besidePane(reachPage: Boolean, close: () -> Unit): Modifier {
    val activity = LocalContext.current.activity()
    if (!reachPage || activity == null) return pointerInput(close) { detectTapGestures { close() } }
    val left = remember { mutableFloatStateOf(0f) }
    return onGloballyPositioned { left.floatValue = it.positionInWindow().x }.pointerInteropFilter { event ->
        val copy = MotionEvent.obtain(event)
        copy.offsetLocation(left.floatValue, 0f)
        activity.dispatchTouchEvent(copy)
        copy.recycle()
        true
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
