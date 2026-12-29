package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.MonetArt
import io.weave.client.ui.theme.paletteTokens

internal val neutralPalettes = setOf(WeavePalette.MINIMAL_LIGHT, WeavePalette.MINIMAL_DARK)
private val gallery = WeavePalette.entries.filterNot { it == WeavePalette.MINIMAL_SYSTEM }

@Composable
internal fun PaletteGallery(selected: WeavePalette, onSelect: (WeavePalette) -> Unit, availableHeight: Dp) {
    val dark = isSystemInDarkTheme()
    val current = selected.resolve(dark)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal)) {
        val columns = when {
            maxWidth < 252.dp || LocalDensity.current.fontScale > 1.5f -> 1
            maxWidth >= 650.dp -> 4
            else -> 2
        }
        // Keep each picture stationary when a theme changes the number of controls beneath it.
        val gap = if (availableHeight < 360.dp) 6.dp else 10.dp
        // Every theme gets the same size, short enough for all eight to share one screen.
        val rows = (gallery.size + columns - 1) / columns
        val artwork = ((availableHeight - gap * (rows - 1)) / rows - 30.dp).coerceIn(56.dp, 104.dp)
        val width = (maxWidth - 10.dp * (columns - 1)) / columns
        val previewSize = with(LocalDensity.current) { IntSize(width.roundToPx(), artwork.roundToPx()) }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
            gallery.chunked(columns).forEach { options ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    options.forEach { option ->
                        PaletteCard(option, current == option, dark, artwork, previewSize, { onSelect(option) }, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteCard(
    option: WeavePalette,
    selected: Boolean,
    dark: Boolean,
    artwork: Dp,
    previewSize: IntSize,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val tokens = remember(option, dark) { paletteTokens(option, dark) }
    val art = MonetArt.forPalette(option)
    val artworkShape = RoundedCornerShape(WeaveUiTokens.radiusMedium)
    val interaction = remember { MutableInteractionSource() }
    val description = rememberAppOwnedCopy()(option.description)
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxHeight().pressScale(interaction, 0.965f)
            .selectable(selected, role = Role.RadioButton, onClick = onClick,
                interactionSource = interaction, indication = WeaveIndication)
            .semantics { stateDescription = description }
            .testTag("settings-swatch-${option.name}"),
    ) {
        Box(
            Modifier.fillMaxWidth().height(artwork)
                .clip(artworkShape)
                .background(tokens.paper)
                .border(
                    if (selected) 2.dp else 0.55.dp,
                    if (selected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.5f),
                    artworkShape,
                ),
        ) {
            if (art != null) {
                MonetPreview(art, dark, previewSize, Modifier.fillMaxSize())
            } else {
                PaletteArtwork(option, tokens, Modifier.fillMaxSize())
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The label sits on the page canvas, not inside the palette preview. Using the
            // preview's ink here made light themes disappear on a dark settings page.
            Text(option.label, modifier = Modifier.weight(1f), color = scheme.onSurface,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 15.sp, lineHeight = 19.sp)
            if (selected) {
                Icon(Icons.Rounded.Check, null, tint = scheme.primary, modifier = Modifier.size(16.dp))
            }
        }
    }
}
