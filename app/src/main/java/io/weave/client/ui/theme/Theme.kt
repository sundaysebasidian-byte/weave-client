package io.weave.client.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.LocalMonetPainting
import io.weave.client.ui.rememberMonetPainting

internal data class PaletteTokens(
    val ink: Color,
    val accent: Color,
    val lavender: Color,
    val coral: Color,
    val canvas: Color,
    val paper: Color,
    val muted: Color,
    val good: Color,
)

internal fun paletteTokens(palette: WeavePalette, dark: Boolean): PaletteTokens = when (palette) {
    WeavePalette.MINIMAL_PAPER -> PaletteTokens(
        ink = Color(0xFF171717), accent = Color(0xFF252525), lavender = Color(0xFFF0F0F0),
        coral = Color(0xFF555555), canvas = Color.White, paper = Color(0xFFFAFAFA),
        muted = Color(0xFF606060), good = Color(0xFF353535),
    )
    // The system choice is resolved before tokens are read; it only needs a branch to be exhaustive.
    WeavePalette.MINIMAL_LIGHT, WeavePalette.MINIMAL_SYSTEM -> PaletteTokens(
        ink = Color(0xFF17222C), accent = Color(0xFF21394B), lavender = Color(0xFFE3E8ED),
        coral = Color(0xFF9A5B00), canvas = Color(0xFFEDF0F3), paper = Color.White,
        muted = Color(0xFF55636F), good = Color(0xFF137A55),
    )
    // Graphite and pearl: a near-neutral canvas, cards that lift by lightness alone and controls in
    // a cool pearl, so colour is left to state (green for verified, amber for caution, red for failure).
    WeavePalette.MINIMAL_DARK -> PaletteTokens(
        ink = Color(0xFFECEEF1), accent = Color(0xFFE4E8ED), lavender = Color(0xFF262A31),
        coral = Color(0xFFF2BE62), canvas = Color(0xFF0C0D10), paper = Color(0xFF191B1F),
        muted = Color(0xFFA3A9B3), good = Color(0xFF6FD3A8),
    )
    WeavePalette.MINIMAL_WHITE_GREEN -> PaletteTokens(
        ink = Color(0xFF151813), accent = Color(0xFF2C6E16), lavender = Color(0xFFEAF2E6),
        coral = Color(0xFF9A5B00), canvas = Color.White, paper = Color(0xFFF9FAF8),
        muted = Color(0xFF646960), good = Color(0xFF2C6E16),
    )
    WeavePalette.IMPRESSION_SUNRISE -> if (dark) {
        PaletteTokens(
            ink = Color(0xFFEAE9E2), accent = Color(0xFF8FBAB1), lavender = Color(0xFFB9ABD0),
            coral = Color(0xFFF2A893), canvas = Color(0xFF172333), paper = Color(0xFF203047),
            muted = Color(0xFFB5BDCB), good = Color(0xFF8CB9AE),
        )
    } else {
        PaletteTokens(
            ink = Color(0xFF3E5875), accent = Color(0xFFA0BAB1), lavender = Color(0xFFB8AAC5),
            coral = Color(0xFFDF9A7D), canvas = Color(0xFFF2ECE2), paper = Color(0xFFFFF9F0),
            muted = Color(0xFF747986), good = Color(0xFF527C74),
        )
    }
    WeavePalette.WATER_LILIES -> if (dark) {
        PaletteTokens(
            ink = Color(0xFFEAF1ED), accent = Color(0xFF8AB7AF), lavender = Color(0xFFB6ABD0),
            coral = Color(0xFFE7AAA3), canvas = Color(0xFF17282B), paper = Color(0xFF203B40),
            muted = Color(0xFFB7C6C7), good = Color(0xFF83B8AE),
        )
    } else {
        PaletteTokens(
            ink = Color(0xFF405D6B), accent = Color(0xFF97BDB5), lavender = Color(0xFFAAA1C3),
            coral = Color(0xFFD7A09A), canvas = Color(0xFFEDF1EE), paper = Color(0xFFFAFCF8),
            muted = Color(0xFF6D7A83), good = Color(0xFF4F7D75),
        )
    }
    WeavePalette.POPPY_FIELD -> if (dark) {
        PaletteTokens(
            ink = Color(0xFFF4EDE2), accent = Color(0xFFAFC39F), lavender = Color(0xFFC7B2C8),
            coral = Color(0xFFE8A088), canvas = Color(0xFF28231F), paper = Color(0xFF3A302B),
            muted = Color(0xFFC5B9AE), good = Color(0xFFA6BE9A),
        )
    } else {
        PaletteTokens(
            ink = Color(0xFF5A5260), accent = Color(0xFFAAB8A0), lavender = Color(0xFFB8A5BD),
            coral = Color(0xFFD88970), canvas = Color(0xFFF3ECE3), paper = Color(0xFFFFF9F0),
            muted = Color(0xFF7D7475), good = Color(0xFF647B67),
        )
    }
    WeavePalette.TWILIGHT_GARDEN -> if (dark) {
        PaletteTokens(
            ink = Color(0xFFEFEAF2), accent = Color(0xFF9FB4CC), lavender = Color(0xFFC3AED0),
            coral = Color(0xFFE9A18A), canvas = Color(0xFF1C2031), paper = Color(0xFF292F49),
            muted = Color(0xFFBEC1D1), good = Color(0xFF9FBAC4),
        )
    } else {
        PaletteTokens(
            ink = Color(0xFF3C456E), accent = Color(0xFF9CAFC0), lavender = Color(0xFFB59DBC),
            coral = Color(0xFFD8947C), canvas = Color(0xFFF0EBF0), paper = Color(0xFFFCF8F1),
            muted = Color(0xFF76758A), good = Color(0xFF5B7780),
        )
    }
}

private fun mix(first: Color, second: Color, secondWeight: Float): Color {
    val weight = secondWeight.coerceIn(0f, 1f)
    return Color(
        red = first.red * (1f - weight) + second.red * weight,
        green = first.green * (1f - weight) + second.green * weight,
        blue = first.blue * (1f - weight) + second.blue * weight,
        alpha = 1f,
    )
}

internal fun materialColors(
    tokens: PaletteTokens,
    dark: Boolean,
    minimalDark: Boolean,
    minimalLight: Boolean,
    minimalWhiteGreen: Boolean,
    minimalPaper: Boolean,
) = if (minimalPaper) {
    lightColorScheme(
        primary = tokens.ink, onPrimary = Color.White,
        primaryContainer = Color(0xFFECECEC), onPrimaryContainer = tokens.ink,
        secondary = tokens.accent, onSecondary = Color.White,
        secondaryContainer = Color(0xFFF0F0F0), onSecondaryContainer = tokens.ink,
        tertiary = tokens.coral, onTertiary = Color.White,
        background = tokens.canvas, onBackground = tokens.ink,
        surface = tokens.paper, onSurface = tokens.ink,
        surfaceVariant = Color(0xFFF2F2F2), onSurfaceVariant = tokens.muted,
        outline = Color(0xFF767676), outlineVariant = Color(0xFFE2E2E2),
        error = Color(0xFFC0282D),
        inverseSurface = tokens.ink, inverseOnSurface = tokens.paper, inversePrimary = Color(0xFFECECEC),
        surfaceContainerLowest = tokens.paper, surfaceContainerLow = tokens.paper,
        surfaceContainer = Color(0xFFF2F2F2), surfaceContainerHigh = Color(0xFFF2F2F2), surfaceContainerHighest = Color(0xFFF2F2F2),
    )
} else if (dark && minimalDark) {
    // Four steps of graphite (canvas, card, raised fill, selected fill) carry the hierarchy; the
    // containers are neutral, so a selection looks lifted, not painted, and pearl marks controls.
    darkColorScheme(
        primary = tokens.accent,
        onPrimary = tokens.canvas,
        primaryContainer = Color(0xFF2C3037),
        onPrimaryContainer = tokens.ink,
        secondary = tokens.good,
        onSecondary = tokens.canvas,
        secondaryContainer = Color(0xFF292C32),
        onSecondaryContainer = tokens.ink,
        tertiary = tokens.coral,
        onTertiary = tokens.canvas,
        background = tokens.canvas,
        onBackground = tokens.ink,
        surface = tokens.paper,
        onSurface = tokens.ink,
        surfaceVariant = Color(0xFF24272C),
        onSurfaceVariant = tokens.muted,
        // Field and button outlines stay visible but recede; pearl takes over on focus.
        outline = Color(0xFF555960),
        outlineVariant = Color(0xFF2B2D33),
        inverseSurface = Color(0xFFE6E8EB),
        inverseOnSurface = Color(0xFF191B1F),
        inversePrimary = Color(0xFF3E4650),
        surfaceTint = tokens.accent,
        scrim = Color.Black,
        // Menus, sheets and cards from Material fall back to these; left unset they would take the
        // library's violet-grey defaults and stand out from every Weave surface.
        surfaceDim = tokens.canvas,
        surfaceBright = Color(0xFF2A2C31),
        surfaceContainerLowest = Color(0xFF08090B),
        surfaceContainerLow = Color(0xFF141519),
        surfaceContainer = Color(0xFF1C1E22),
        surfaceContainerHigh = Color(0xFF212328),
        surfaceContainerHighest = Color(0xFF292C32),
        error = Color(0xFFFF8A80),
        onError = Color(0xFF3A1410),
    )
} else if (!dark && minimalWhiteGreen) {
    lightColorScheme(
        primary = Color(0xFF2C6E16),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE6F0DF),
        onPrimaryContainer = Color(0xFF204F11),
        secondary = Color(0xFF2C6E16),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFEAF2E6),
        onSecondaryContainer = Color(0xFF23401A),
        tertiary = Color(0xFF9A5B00),
        onTertiary = Color.White,
        background = Color.White,
        onBackground = Color(0xFF151813),
        surface = Color(0xFFF9FAF8),
        onSurface = Color(0xFF151813),
        surfaceVariant = Color(0xFFF1F3F0),
        onSurfaceVariant = Color(0xFF60665C),
        outline = Color(0xFF858D7F),
        outlineVariant = Color(0xFFE0E5DC),
        error = Color(0xFFC0282D),
        inverseSurface = Color(0xFF151813), inverseOnSurface = Color(0xFFF9FAF8), inversePrimary = Color(0xFFE6F0DF),
        surfaceContainerLowest = Color(0xFFF9FAF8), surfaceContainerLow = Color(0xFFF9FAF8),
        surfaceContainer = Color(0xFFF1F3F0), surfaceContainerHigh = Color(0xFFF1F3F0), surfaceContainerHighest = Color(0xFFF1F3F0),
    )
} else if (!dark && minimalLight) {
    // Minimal light puts white cards on one cool grey canvas, so a card is told apart by its own
    // tone instead of an outline. Ink is the only control colour; green, amber and red are states.
    lightColorScheme(
        primary = tokens.accent,
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD9E5EE),
        onPrimaryContainer = Color(0xFF17303F),
        secondary = tokens.good,
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFD8F0E5),
        onSecondaryContainer = Color(0xFF0E3D2B),
        tertiary = tokens.coral,
        onTertiary = Color.White,
        background = tokens.canvas,
        onBackground = tokens.ink,
        surface = tokens.paper,
        onSurface = tokens.ink,
        surfaceVariant = tokens.lavender,
        onSurfaceVariant = tokens.muted,
        outline = Color(0xFF6F7D89),
        outlineVariant = Color(0xFFD1D8DE),
        error = Color(0xFFC0282D),
        inverseSurface = tokens.ink, inverseOnSurface = tokens.paper, inversePrimary = Color(0xFFD9E5EE),
        surfaceContainerLowest = tokens.paper, surfaceContainerLow = tokens.paper,
        surfaceContainer = tokens.lavender, surfaceContainerHigh = tokens.lavender, surfaceContainerHighest = tokens.lavender,
    )
} else if (dark) {
    darkColorScheme(
        primary = tokens.accent,
        onPrimary = tokens.ink,
        primaryContainer = mix(tokens.accent, tokens.canvas, 0.30f),
        onPrimaryContainer = tokens.ink,
        secondary = tokens.lavender,
        onSecondary = tokens.ink,
        secondaryContainer = mix(tokens.lavender, tokens.canvas, 0.30f),
        onSecondaryContainer = tokens.ink,
        tertiary = Color(0xFFEBC07E),
        onTertiary = tokens.ink,
        background = tokens.canvas,
        onBackground = tokens.ink,
        surface = tokens.paper,
        onSurface = tokens.ink,
        surfaceVariant = mix(tokens.paper, tokens.accent, 0.24f),
        onSurfaceVariant = tokens.muted,
        outline = tokens.muted.copy(alpha = 0.65f),
        outlineVariant = tokens.muted.copy(alpha = 0.34f),
        // The canvas keeps its coral elsewhere; a failure must not look like a caution.
        error = Color(0xFFFF8A80),
        inverseSurface = tokens.ink, inverseOnSurface = tokens.paper, inversePrimary = tokens.paper,
        surfaceContainerLowest = tokens.paper, surfaceContainerLow = tokens.paper,
        surfaceContainer = mix(tokens.paper, tokens.accent, 0.24f), surfaceContainerHigh = mix(tokens.paper, tokens.accent, 0.24f), surfaceContainerHighest = mix(tokens.paper, tokens.accent, 0.24f),
    )
} else {
    lightColorScheme(
        primary = tokens.ink,
        onPrimary = tokens.paper,
        primaryContainer = tokens.accent,
        onPrimaryContainer = tokens.ink,
        secondary = tokens.good,
        onSecondary = tokens.paper,
        secondaryContainer = mix(tokens.canvas, tokens.lavender, 0.42f),
        onSecondaryContainer = tokens.ink,
        tertiary = tokens.coral,
        onTertiary = tokens.paper,
        background = tokens.canvas,
        onBackground = tokens.ink,
        surface = tokens.paper,
        onSurface = tokens.ink,
        surfaceVariant = mix(tokens.canvas, tokens.accent, 0.24f),
        onSurfaceVariant = tokens.muted,
        outline = tokens.muted.copy(alpha = 0.34f),
        outlineVariant = tokens.muted.copy(alpha = 0.18f),
        error = Color(0xFFB3261E),
        inverseSurface = tokens.ink, inverseOnSurface = tokens.paper, inversePrimary = tokens.accent,
        surfaceContainerLowest = tokens.paper, surfaceContainerLow = tokens.paper,
        surfaceContainer = mix(tokens.canvas, tokens.accent, 0.24f), surfaceContainerHigh = mix(tokens.canvas, tokens.accent, 0.24f), surfaceContainerHighest = mix(tokens.canvas, tokens.accent, 0.24f),
    )
}

/**
 * One job per size: 36 page title, 25 metric and total, 21 card and sheet title, 16 section title,
 * 15 list, 14 text action, 13 supporting line and 12 for captions, the smallest text the app shows.
 * Home's status alone is 52. Only the status and page titles use the serif face; everything a user
 * compares or scans stays in the sans face with tabular figures where it holds numbers.
 */
private val WeaveTypography = Typography(
    displayMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 52.sp,
        lineHeight = 56.sp,
        letterSpacing = (-1).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 36.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 25.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 25.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.45).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 21.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.18).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 21.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.10).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
)

/** Arabic letters join, so tracking pulls words apart and even breaks them across lines. */
private val UntrackedTypography = WeaveTypography.run {
    fun TextStyle.untracked() = copy(letterSpacing = 0.sp)
    copy(
        displayMedium = displayMedium.untracked(),
        displaySmall = displaySmall.untracked(),
        headlineLarge = headlineLarge.untracked(),
        headlineMedium = headlineMedium.untracked(),
        headlineSmall = headlineSmall.untracked(),
        titleLarge = titleLarge.untracked(),
    )
}

/** What stands above a list or heads a card: larger than the rows under it, so it is seen first. */
internal val WeaveSectionTitle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 16.sp,
    lineHeight = 22.sp,
)

private val WeaveShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

val LocalWeavePalette = staticCompositionLocalOf { WeavePalette.MINIMAL_LIGHT }

/**
 * The surface tones of the dark finish: cards lit from above, controls raised on recessed tracks.
 * Null on light canvases. Minimal dark mode uses its tuned graphite; art palettes in system dark
 * mode get the same finish in tones taken from their own canvas, so their hues are kept.
 */
@androidx.compose.runtime.Immutable
data class GraphiteTones(
    /** A control lifted off a card: selected segment, dock pill, icon tile. */
    val raised: Color,
    /** A track pressed into a card: segmented control, unchecked switch. */
    val sunken: Color,
    /** Dialogs float one step above cards. */
    val floating: Color,
    val thumbOff: Color,
)

val LocalGraphiteTones = staticCompositionLocalOf<GraphiteTones?> { null }

internal val MinimalGraphiteTones = GraphiteTones(
    raised = Color(0xFF2C3037),
    sunken = Color(0xFF0F1013),
    floating = Color(0xFF1D1F24),
    thumbOff = Color(0xFF82888F),
)

private fun graphiteTones(palette: WeavePalette, dark: Boolean, scheme: androidx.compose.material3.ColorScheme): GraphiteTones? = when {
    !dark || palette == WeavePalette.MINIMAL_PAPER -> null
    palette == WeavePalette.MINIMAL_DARK -> MinimalGraphiteTones
    else -> GraphiteTones(
        raised = mix(scheme.surface, Color.White, 0.07f),
        sunken = mix(scheme.background, Color.Black, 0.18f),
        floating = mix(scheme.surface, Color.White, 0.025f),
        thumbOff = mix(scheme.onSurfaceVariant, scheme.surface, 0.28f),
    )
}

/** null keeps both the system splash and the app responsive to day/night changes. */
internal val WeavePalette.fixedDarkMode: Boolean?
    get() = when {
        forceDark -> true
        this == WeavePalette.MINIMAL_LIGHT || this == WeavePalette.MINIMAL_PAPER ||
            this == WeavePalette.MINIMAL_WHITE_GREEN -> false
        else -> null
    }

@Composable
fun WeaveTheme(
    palette: WeavePalette = WeavePalette.MINIMAL_LIGHT,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) = WeaveResolvedTheme(palette.resolve(darkTheme), darkTheme, content)

@Composable
private fun WeaveResolvedTheme(
    palette: WeavePalette,
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    // Minimal mode is an explicit user choice. Art themes retain the system dark-mode behavior
    // they had before the appearance picker gained groups.
    val resolvedDarkTheme = palette.fixedDarkMode ?: darkTheme
    val tokens = androidx.compose.runtime.remember(palette, resolvedDarkTheme) { paletteTokens(palette, resolvedDarkTheme) }
    val colorScheme = androidx.compose.runtime.remember(palette, resolvedDarkTheme) {
        materialColors(
            tokens = tokens,
            dark = resolvedDarkTheme,
            minimalDark = palette.forceDark,
            minimalLight = palette == WeavePalette.MINIMAL_LIGHT,
            minimalWhiteGreen = palette == WeavePalette.MINIMAL_WHITE_GREEN,
            minimalPaper = palette == WeavePalette.MINIMAL_PAPER,
        )
    }
    // System bar icons follow the app's palette, not the system theme: a dark palette on a light
    // system would otherwise leave dark icons on a dark canvas.
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.DisposableEffect(view, resolvedDarkTheme, colorScheme.background) {
            // Apply with this composition, before the first draw, including on a recovery screen.
            val window = generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
                .filterIsInstance<android.app.Activity>().firstOrNull()?.window
            if (window != null) {
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(colorScheme.background.toArgb()))
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !resolvedDarkTheme
                    isAppearanceLightNavigationBars = !resolvedDarkTheme
                }
            }
            onDispose { }
        }
    }
    val rippleConfig = androidx.compose.runtime.remember(colorScheme.primary) {
        androidx.compose.material3.RippleConfiguration(
            color = colorScheme.primary,
            rippleAlpha = androidx.compose.material.ripple.RippleAlpha(
                draggedAlpha = 0.10f,
                focusedAlpha = 0.10f,
                hoveredAlpha = 0.06f,
                pressedAlpha = 0.10f,
            ),
        )
    }
    val graphite = androidx.compose.runtime.remember(palette, resolvedDarkTheme, colorScheme) {
        graphiteTones(palette, resolvedDarkTheme, colorScheme)
    }
    val painting = rememberMonetPainting(palette, resolvedDarkTheme)
    CompositionLocalProvider(
        LocalWeavePalette provides palette, LocalGraphiteTones provides graphite,
        LocalMonetPainting provides painting,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) UntrackedTypography else WeaveTypography,
            shapes = WeaveShapes,
            content = {
                // A transparent Scaffold/custom glass Box has no Surface to supply this.
                // Without an explicit root content color, uncolored titles/icons stay black
                // even when the color scheme itself correctly switches to dark mode.
                // One press language everywhere: custom clickables get Weave's soft light, and
                // Material components keep their ripple but in the palette's own ink, quieter.
                CompositionLocalProvider(
                    LocalContentColor provides colorScheme.onBackground,
                    androidx.compose.foundation.LocalIndication provides io.weave.client.ui.WeaveIndication,
                    androidx.compose.material3.LocalRippleConfiguration provides rippleConfig,
                    content = content,
                )
            },
        )
    }
}
