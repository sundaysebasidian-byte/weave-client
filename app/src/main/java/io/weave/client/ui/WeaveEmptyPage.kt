package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The page's one action, shaped like the update sheet's. */
@Composable
internal fun WeavePrimaryAction(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = if (LocalMonetPainting.current != null && isGraphite())
        ButtonDefaults.buttonColors(containerColor = scheme.onSurface, contentColor = scheme.surface)
    else ButtonDefaults.buttonColors()
    Button(
        onClick, modifier.heightIn(min = WeaveUiTokens.actionHeight), enabled = enabled,
        shape = RoundedCornerShape(WeaveUiTokens.actionRadius), elevation = null, colors = colors,
        contentPadding = PaddingValues(10.dp), content = content,
    )
}

/** Height of a page's stroke; a phone on its side keeps the room for what can be read and pressed. */
@Composable
internal fun pageStrokeHeight(): Dp {
    val compact = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height < 500.dp.roundToPx() }
    return if (compact) 72.dp else 150.dp
}

/**
 * Fills the space it is given: [top] stays at the top, [bottom] rests on the lower edge, and both scroll
 * together once they no longer fit. Without a bounded height the two simply follow each other.
 */
@Composable
internal fun SpreadColumn(
    modifier: Modifier = Modifier,
    top: @Composable ColumnScope.() -> Unit,
    bottom: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val bounded = constraints.hasBoundedHeight
        val height = maxHeight
        Column(if (bounded) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().then(if (bounded) Modifier.heightIn(min = height) else Modifier),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, content = top)
                Column(Modifier.fillMaxWidth(), content = bottom)
            }
        }
    }
}

/** A page with nothing on it yet: one finished stroke, one line that says so, and the way on. */
@Composable
internal fun WeaveEmptyPage(
    headline: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionModifier: Modifier = Modifier,
    actionEnabled: Boolean = true,
) {
    SpreadColumn(modifier, top = {
        Spacer(Modifier.height(32.dp))
        UpdateStrand(UpdateStroke.COMPLETE, 0, false, null, Modifier.fillMaxWidth().height(pageStrokeHeight()))
        Spacer(Modifier.height(22.dp))
        Text(
            headline, Modifier.fillMaxWidth(), translate = false, textAlign = TextAlign.Center,
            fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium, fontSize = 28.sp, lineHeight = 36.sp,
        )
        if (detail != null) Text(
            detail, Modifier.fillMaxWidth().padding(top = 8.dp), translate = false, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp,
        )
    }, bottom = {
        if (actionLabel != null && onAction != null) WeavePrimaryAction(
            onAction, actionModifier.fillMaxWidth().padding(top = 22.dp, bottom = 4.dp), actionEnabled,
        ) { Text(actionLabel, translate = false, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }
    })
}
