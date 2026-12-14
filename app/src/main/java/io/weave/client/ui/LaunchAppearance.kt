package io.weave.client.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Resources
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.data.QuickStartStore
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.fixedDarkMode

/** Called only after reading the real profile. This override affects the next OS splash, not uiMode. */
internal fun Activity.syncLaunchPalette(store: QuickStartStore, palette: WeavePalette) {
    val previous = store.launchPalette()
    if (previous == palette) return
    if (Build.VERSION.SDK_INT >= 31 && previous.fixedDarkMode != palette.fixedDarkMode) {
        try {
            splashScreen.setSplashScreenTheme(
                when (palette.fixedDarkMode) {
                    true -> R.style.Theme_Weave_LaunchDark
                    false -> R.style.Theme_Weave_LaunchLight
                    null -> Resources.ID_NULL
                },
            )
        } catch (failure: RuntimeException) {
            // A vendor refusing the optional override must not prevent startup. Retry next launch.
            android.util.Log.w("WeaveStartup", "Launch theme unavailable: ${failure.javaClass.simpleName}")
            return
        }
    }
    store.setLaunchPalette(palette)
}

/** Move only the interactive page. No translucent offscreen buffer, overlay or navigation movement. */
@Composable
internal fun Modifier.launchEntrance(allowed: Boolean): Modifier {
    var active by remember { mutableStateOf(allowed && ValueAnimator.areAnimatorsEnabled()) }
    if (!active) return this
    if (!allowed || !homeMotionAllowed()) {
        SideEffect { active = false }
        return this
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(WeaveMotion.QUICK_MS, easing = LinearOutSlowInEasing))
        active = false
    }
    return graphicsLayer {
        translationY = 6.dp.toPx() * (1f - progress.value)
    }
}
