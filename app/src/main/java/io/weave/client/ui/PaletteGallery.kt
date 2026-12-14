package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.paletteTokens

internal val neutralPalettes = setOf(WeavePalette.MINIMAL_LIGHT, WeavePalette.MINIMAL_DARK)
private val gallery = WeavePalette.entries.filterNot { it == WeavePalette.MINIMAL_SYSTEM }

@Composable
internal fun PaletteGallery(selected: WeavePalette, onSelect: (WeavePalette) -> Unit) {
    val dark = isSystemInDarkTheme()
    val current = selected.resolve(dark)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal)) {
        val columns = when {
            maxWidth < 252.dp || LocalDensity.current.fontScale > 1.5f -> 1
            maxWidth >= 650.dp -> 4
            else -> 2
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            gallery.chunked(columns).forEach { options ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    options.forEach { option ->
                        PaletteCard(option, current == option, dark, { onSelect(option) }, Modifier.weight(1f))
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
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val tokens = remember(option, dark) { paletteTokens(option, dark) }
    val shape = RoundedCornerShape(17.dp)
    val interaction = remember { MutableInteractionSource() }
    val description = rememberAppOwnedCopy()(option.description)
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxHeight().pressScale(interaction, 0.965f)
            .clip(shape).background(tokens.paper)
            .border(if (selected) 1.6.dp else 0.7.dp,
                if (selected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.55f), shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick,
                interactionSource = interaction, indication = WeaveIndication)
            .semantics { stateDescription = description }
            .testTag("settings-swatch-${option.name}"),
    ) {
        PaletteArtwork(option, tokens, Modifier.fillMaxWidth().height(70.dp))
        Row(
            Modifier.fillMaxWidth().padding(start = 13.dp, end = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(option.label, modifier = Modifier.weight(1f), color = tokens.ink,
                fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp)
            if (selected) Icon(Icons.Rounded.Check, null, tint = tokens.ink, modifier = Modifier.size(17.dp))
        }
    }
}
