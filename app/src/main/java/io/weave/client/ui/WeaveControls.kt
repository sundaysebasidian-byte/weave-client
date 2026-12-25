package io.weave.client.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.OutlinedButton as MaterialOutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.material3.FilterChip as MaterialFilterChip
import androidx.compose.material3.LinearProgressIndicator as MaterialLinearProgressIndicator
import androidx.compose.material3.OutlinedTextField as MaterialOutlinedTextField

/*
 * Material's controls in the app's own dress. They keep Material's names and signatures, like Text
 * in this package, so a screen gets the app's look simply by not importing the Material one.
 */

private val ChipShape = RoundedCornerShape(WeaveUiTokens.radiusSmall)
private val ActionShape = RoundedCornerShape(WeaveUiTokens.actionRadius)
/** Room for a label that wraps in a longer language, without a pill's wide ends. */
private val ActionPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)

/** The one filled action of a page, sheet or card. */
@Composable
internal fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    MaterialButton(
        onClick, modifier.heightIn(min = WeaveUiTokens.minTouchTarget).pressScale(source), enabled, ActionShape,
        elevation = null, contentPadding = ActionPadding, interactionSource = source,
    ) { ProvideTextStyle(MaterialTheme.typography.titleMedium) { content() } }
}

/** A second action beside or under the filled one. */
@Composable
internal fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val edge = MaterialTheme.colorScheme.outline
    MaterialOutlinedButton(
        onClick, modifier.heightIn(min = WeaveUiTokens.minTouchTarget).pressScale(source), enabled, ActionShape,
        border = BorderStroke(1.dp, if (enabled) edge else edge.copy(alpha = edge.alpha * 0.5f)),
        contentPadding = ActionPadding, interactionSource = source,
    ) { ProvideTextStyle(MaterialTheme.typography.titleMedium) { content() } }
}
private val FieldShape = RoundedCornerShape(WeaveUiTokens.radiusMedium)

/** A soft key that takes the palette's accent when chosen, and answers a tap with a light tick. */
@Composable
internal fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val source = remember { MutableInteractionSource() }
    val graphite = isGraphite()
    val rest = scheme.surfaceVariant.copy(alpha = if (graphite) 0.7f else 0.6f)
    val container by animateColorAsState(
        if (selected) weaveSelectedColor() else rest, WeaveMotion.quick(), label = "chip",
    )
    val edge by animateColorAsState(
        scheme.primary.copy(alpha = if (selected && enabled) 0.14f else 0f), WeaveMotion.quick(), label = "chip-edge",
    )
    MaterialFilterChip(
        selected = selected,
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onClick()
        },
        label = label,
        modifier = modifier.pressScale(source),
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        shape = ChipShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = container,
            selectedContainerColor = container,
            disabledContainerColor = rest.copy(alpha = rest.alpha * 0.5f),
            disabledSelectedContainerColor = weaveSelectedColor().copy(alpha = 0.5f),
            labelColor = scheme.onSurfaceVariant,
            selectedLabelColor = weaveOnSelectedColor(),
            iconColor = scheme.onSurfaceVariant,
            selectedLeadingIconColor = weaveOnSelectedColor(),
            selectedTrailingIconColor = weaveOnSelectedColor(),
        ),
        border = BorderStroke(1.dp, edge),
        interactionSource = source,
    )
}

/** A quiet, softly filled field. Only the one being edited has a strong outline. */
@Composable
private fun weaveFieldColors(): TextFieldColors {
    val scheme = MaterialTheme.colorScheme
    val fill = scheme.surfaceVariant.copy(alpha = 0.38f)
    return OutlinedTextFieldDefaults.colors(
        unfocusedContainerColor = fill,
        focusedContainerColor = Color.Transparent,
        disabledContainerColor = fill.copy(alpha = 0.2f),
        errorContainerColor = scheme.error.copy(alpha = 0.05f),
        unfocusedBorderColor = scheme.outlineVariant,
        focusedBorderColor = scheme.primary,
        disabledBorderColor = scheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
internal fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = FieldShape,
    colors: TextFieldColors = weaveFieldColors(),
) = MaterialOutlinedTextField(
    value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon,
    prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine,
    maxLines, minLines, interactionSource, shape, colors,
)

@Composable
internal fun OutlinedTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = FieldShape,
    colors: TextFieldColors = weaveFieldColors(),
) = MaterialOutlinedTextField(
    value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon,
    prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine,
    maxLines, minLines, interactionSource, shape, colors,
)

/** One continuous bar that glides to its new value instead of jumping. */
@Composable
internal fun LinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = ProgressIndicatorDefaults.linearColor,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
) {
    val shown by animateFloatAsState(progress().let { if (it.isNaN()) 0f else it.coerceIn(0f, 1f) }, WeaveSprings.slowSpatial(), label = "progress")
    MaterialLinearProgressIndicator(
        progress = { shown.coerceIn(0f, 1f) }, modifier = modifier, color = color, trackColor = trackColor,
        strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
    )
}

@Composable
internal fun LinearProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = ProgressIndicatorDefaults.linearColor,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
) = MaterialLinearProgressIndicator(modifier, color, trackColor, StrokeCap.Round, 0.dp)

/** Wraps a switch action so turning something on and off feels different under the finger. */
@Composable
internal fun rememberToggleFeedback(onChange: (Boolean) -> Unit): (Boolean) -> Unit {
    val haptics = LocalHapticFeedback.current
    return remember(onChange, haptics) {
        { on ->
            haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            onChange(on)
        }
    }
}
