package io.weave.client.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.weave.client.core.vpn.VpnRuntimeState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Both tools share this Activity's slots. A path recovery changes revision but keeps connectedSince. */
internal class ExitColorModel : ViewModel() {
    var session = ExitSlots()
        private set

    init {
        viewModelScope.launch {
            VpnRuntimeState.snapshot.map { it.connectedSince }.distinctUntilChanged().collect {
                session = ExitSlots()
            }
        }
    }
}

internal class ExitSlots {
    var indices: Map<String, Int> = emptyMap()
        private set

    fun observe(exits: Iterable<FlowExit>) {
        indices = assignProxySlots(indices, exits)
    }
}

// Some palettes use the same ink for primary and onSurface. Choose the remaining two
// shades by distance from both the card and every colour already in use.
internal fun proxyColors(scheme: ColorScheme): List<Color> {
    fun distance(a: Color, b: Color): Float {
        val r = a.red - b.red
        val g = a.green - b.green
        val blue = a.blue - b.blue
        return r * r + g * g + blue * blue
    }
    val choices = listOf(
        scheme.onSurface, scheme.onSurfaceVariant,
        lerp(scheme.primary, scheme.surface, 0.36f), lerp(scheme.tertiary, scheme.surface, 0.36f),
        lerp(scheme.primary, scheme.surface, 0.56f), lerp(scheme.tertiary, scheme.surface, 0.56f),
        lerp(scheme.tertiary, scheme.onSurface, 0.5f),
    )
    val colors = mutableListOf(scheme.primary, scheme.tertiary)
    while (colors.size < PROXY_COLOR_COUNT) {
        colors += choices.maxBy { candidate ->
            minOf(distance(candidate, scheme.surface), colors.minOf { distance(candidate, it) })
        }
    }
    return colors
}

internal class ExitColors(val slots: ExitSlots, val proxies: List<Color>)

@Composable
internal fun rememberExitColors(): ExitColors {
    val model = viewModel<ExitColorModel>()
    // The screen is keyed by runtime revision. Keep even the last frame of an outgoing
    // session paired with its own slots while the Activity moves to the next one.
    val slots = remember(model) { model.session }
    val scheme = MaterialTheme.colorScheme
    return remember(slots, scheme.primary, scheme.tertiary, scheme.surface, scheme.onSurface, scheme.onSurfaceVariant) {
        ExitColors(slots, proxyColors(scheme))
    }
}

@Composable
internal fun FlowExit.ink(colors: ExitColors): Color {
    val scheme = MaterialTheme.colorScheme
    return when (kind) {
        ConnectionRouteKind.PROXY -> colors.proxies[colors.slots.indices.getValue(name)]
        ConnectionRouteKind.DIRECT -> weaveToneColor(WeaveStatusTone.POSITIVE)
        ConnectionRouteKind.REJECT -> weaveToneColor(WeaveStatusTone.CRITICAL)
        ConnectionRouteKind.UNKNOWN -> scheme.onSurfaceVariant
    }
}
