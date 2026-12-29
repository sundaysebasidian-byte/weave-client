package io.weave.client.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.background
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.positionOnScreen
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

/**
 * The app's motion vocabulary. Motion is reserved for feedback: a state changed, a choice was
 * made, a group opened or a screen moved. The home and update strokes manage their own
 * continuous motion while visible and stay still when system animations are off.
 */
internal object WeaveMotion {
    /** Press, toggle and selection feedback. */
    const val QUICK_MS = 140
    /** Color and content changes that follow a state transition. */
    const val STANDARD_MS = 220
    /** Expanding groups and larger layout changes. */
    const val EMPHASIZED_MS = 300

    fun <T> quick(): FiniteAnimationSpec<T> = tween(QUICK_MS, easing = FastOutSlowInEasing)
    fun <T> standard(): FiniteAnimationSpec<T> = tween(STANDARD_MS, easing = FastOutSlowInEasing)
    /** Spring back after a gesture lets go: settles fast with a hint of follow-through. */
    fun <T> settle(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)

    /** A tab tap that slides to the next page: quick off the mark, then a long soft landing, no overshoot. */
    fun <T> pageSlide(): FiniteAnimationSpec<T> = tween(PAGE_SLIDE_MS, easing = PageEasing)
    /** A tab tap to a farther page: the dock pill glides over while the new page fades in. */
    fun <T> pageJump(): FiniteAnimationSpec<T> = tween(PAGE_JUMP_MS, easing = PageEasing)
    const val PAGE_SLIDE_MS = 300
    const val PAGE_JUMP_MS = 240
    private val PageEasing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Content swap for a status headline: the new state fades in while the old one leaves fast. */
    val statusEnter: EnterTransition = fadeIn(tween(STANDARD_MS, easing = LinearOutSlowInEasing))
    val statusExit: ExitTransition = fadeOut(tween(QUICK_MS))

    /** Disclosure for expandable groups and inline notices. */
    val expandEnter: EnterTransition =
        expandVertically(tween<IntSize>(EMPHASIZED_MS, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) +
            fadeIn(tween(STANDARD_MS, delayMillis = 60))
    val expandExit: ExitTransition =
        shrinkVertically(tween<IntSize>(STANDARD_MS, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top) +
            fadeOut(tween(QUICK_MS))
}

/**
 * Rotation for a disclosure chevron. It animates once per expand/collapse and then rests.
 */
@Composable
internal fun disclosureRotation(expanded: Boolean): Float {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = WeaveMotion.standard(),
        label = "disclosure-rotation",
    )
    return rotation
}

/**
 * A gentle press response for tappable glass surfaces. It animates only while a finger is down,
 * so idle lists pay nothing for it.
 */
@Composable
internal fun Modifier.pressScale(interactionSource: InteractionSource, pressedScale: Float = 0.975f): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        // Critically damped: a press confirms the touch without a decorative bounce.
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "press-scale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Tabular figures keep changing throughput numbers from jittering sideways. */
internal val TabularNumbers = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum")

/**
 * Full-screen tools are separate windows, so the page under them stays resumed and would keep
 * drawing its continuous motion where nobody can see it.
 */
internal object CoveredPage {
    private val screens = androidx.compose.runtime.mutableIntStateOf(0)
    val covered: Boolean get() = screens.intValue > 0

    fun cover() { screens.intValue++ }

    fun uncover() { screens.intValue = (screens.intValue - 1).coerceAtLeast(0) }
}

private val ScreenOpenSpring = spring<Float>(dampingRatio = 0.86f, stiffness = 340f)

/**
 * Full-screen tool surface (connections, logs, rule sets, groups, backup) that shares the app's
 * atmosphere, header rhythm and safe-area handling.
 */
@Composable
internal fun WeaveToolScreen(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    /** Blocks screenshots/recents previews; dialog windows do not inherit the activity flag. */
    secure: Boolean = false,
    /** False for a name the user or a provider chose. */
    translateTitle: Boolean = true,
    translateSubtitle: Boolean = true,
    /** On a tablet, whether the page beside this one still answers touches. */
    reachPage: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    fullWidthSubtitle: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pane = sidePaneWidth()
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    // The screen grows out of the touch that opened it, follows a predictive back gesture and
    // shrinks away when it closes. The dialog window's own animation and dim are replaced by this.
    val touch = androidx.compose.runtime.remember { WeaveTouch.recent() }
    val appear = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    val back = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    val fromLeft = androidx.compose.runtime.remember { booleanArrayOf(true) }
    val origin = androidx.compose.runtime.remember { floatArrayOf(0f, 0f) }
    var closing by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val dismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    androidx.compose.runtime.LaunchedEffect(Unit) { appear.animateTo(1f, ScreenOpenSpring) }
    // Only a settled screen hides the page below; opening, closing and a back gesture show it.
    val settled = androidx.compose.runtime.remember {
        androidx.compose.runtime.derivedStateOf { appear.value == 1f && back.value == 0f && !closing }
    }
    val covering = settled.value
    androidx.compose.runtime.DisposableEffect(covering, pane == null) {
        val covers = covering && pane == null
        if (covers) CoveredPage.cover()
        onDispose { if (covers) CoveredPage.uncover() }
    }
    androidx.compose.runtime.DisposableEffect(pane != null && !closing) {
        val beside = pane != null && !closing
        if (beside) SidePane.opened()
        onDispose { if (beside) SidePane.closed() }
    }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                appear.animateTo(0f, tween(230, easing = androidx.compose.animation.core.FastOutLinearInEasing))
                dismiss()
                // A screen that declines to close comes back rather than staying invisible.
                kotlinx.coroutines.delay(150)
                back.snapTo(0f)
                closing = false
                appear.animateTo(1f, ScreenOpenSpring)
            }
        }
    }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        ),
    ) {
        val view = androidx.compose.ui.platform.LocalView.current
        val painting = LocalMonetPainting.current
        val lightCanvas = MaterialTheme.colorScheme.background.luminance() > 0.5f
        androidx.compose.runtime.SideEffect {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { window ->
                window.setWindowAnimations(0)
                // Its own window, so the clock and battery need the palette's contrast here too.
                androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = painting?.darkIcons ?: lightCanvas
                    isAppearanceLightNavigationBars = lightCanvas
                }
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
        }
        androidx.activity.compose.PredictiveBackHandler(enabled = !closing) { events ->
            try {
                events.collect { event ->
                    fromLeft[0] = event.swipeEdge == androidx.activity.BackEventCompat.EDGE_LEFT
                    back.snapTo(event.progress)
                }
                close()
            } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                scope.launch { back.animateTo(0f, WeaveSprings.spatial()) }
                throw cancelled
            }
        }
        if (pane == null) Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = appear.value.coerceIn(0f, 1f) * (1f - 0.5f * back.value) }
                .background(Color.Black.copy(alpha = 0.3f)),
        )
        Row(Modifier.fillMaxSize()) {
            if (pane != null) Box(Modifier.weight(1f).fillMaxHeight().besidePane(reachPage, close))
            Box(
                modifier = (if (pane == null) Modifier.fillMaxSize() else Modifier.width(pane).fillMaxHeight())
                    .onGloballyPositioned {
                        val p = it.positionOnScreen()
                        origin[0] = p.x
                        origin[1] = p.y
                    }
                    .graphicsLayer {
                        val p = appear.value
                        val b = back.value
                        if (pane != null) {
                            val away = if (rtl) -1f else 1f
                            translationX = away * size.width * (1f - p + 0.12f * b)
                            return@graphicsLayer
                        }
                        val scale = (0.74f + 0.26f * p) * (1f - 0.1f * b)
                        scaleX = scale
                        scaleY = scale
                        // Opaque early, so the screen reads as growing out of the row, not fading in.
                        alpha = (p * 2f).coerceIn(0f, 1f)
                        translationX = (if (fromLeft[0]) 1f else -1f) * b * 22.dp.toPx()
                        transformOrigin = touch?.let {
                            androidx.compose.ui.graphics.TransformOrigin(
                                ((it.x - origin[0]) / size.width).coerceIn(0f, 1f),
                                ((it.y - origin[1]) / size.height).coerceIn(0f, 1f),
                            )
                        } ?: androidx.compose.ui.graphics.TransformOrigin.Center
                        val round = maxOf(1f - p, b)
                        clip = round > 0f
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(34.dp.toPx() * round.coerceIn(0f, 1f))
                    }
                    .recordWeaveTouches(),
            ) {
                var titleHeight by remember { mutableIntStateOf(0) }
                val density = LocalDensity.current
                val compact = painting != null && with(density) {
                    LocalWindowInfo.current.containerSize.height - WindowInsets.ime.getBottom(this) < 460.dp.roundToPx()
                }
                // Body content may start with an unboxed label. Finish the fade before its viewport.
                val gap = when {
                    painting == null -> 8.dp
                    compact -> 12.dp
                    else -> 40.dp
                }
                MonetAtmosphere(
                    modifier = Modifier.fillMaxSize(),
                    headerHeight = with(density) { titleHeight.toDp() },
                    smallText = subtitle != null || fullWidthSubtitle != null,
                    fadeHeight = gap,
                )
                if (pane != null) Box(Modifier.width(0.5.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                // The screen is its own window, so it hosts its own notices above the content.
                DialogNoticeHost(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        val measure = if (painting == null) Modifier else Modifier.onSizeChanged { titleHeight = it.height }
                        Column(measure) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = WeaveUiTokens.screenHorizontal - WeaveUiTokens.headerActionSlack)
                                    .padding(top = 10.dp, bottom = if (fullWidthSubtitle == null) 10.dp else 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                HeaderActionButton(
                                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = localizedContentDescription("返回"),
                                    onClick = close,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    // Actions sit beside the title, so cap it at two lines rather than letting a
                                    // long translation push the content down at large font scales.
                                    Text(
                                        title,
                                        color = painting?.ink ?: Color.Unspecified,
                                        style = MaterialTheme.typography.titleLarge,
                                        translate = translateTitle,
                                        maxLines = 2,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.semantics { heading() },
                                    )
                                    if (subtitle != null) {
                                        Text(
                                            subtitle,
                                            translate = translateSubtitle,
                                            color = painting?.ink ?: MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                            maxLines = 2,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                                        )
                                    }
                                }
                                actions()
                            }
                            fullWidthSubtitle?.invoke()
                        }
                        if (painting == null) {
                            WeaveInsetDivider(modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal))
                        }
                        Spacer(Modifier.height(gap))
                        content()
                    }
                }
            }
        }
    }
}

/**
 * A compact area chart for recent samples. Samples are drawn relative to the window maximum;
 * an all-zero window renders as a flat baseline instead of dividing by zero.
 */
@Composable
internal fun Sparkline(
    samples: List<Long>,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    Spacer(modifier.drawWithCache {
        if (samples.size < 2) return@drawWithCache onDrawBehind { }
        val line = Path()
        val fill = Path()
        writeSparklineGeometry(
            samples = samples,
            width = size.width,
            height = size.height,
            moveTo = { x, y -> line.moveTo(x, y) },
            cubicTo = { x1, y1, x2, y2, x3, y3 -> line.cubicTo(x1, y1, x2, y2, x3, y3) },
            finish = { firstX, lastX ->
                fill.addPath(line)
                fill.lineTo(lastX, size.height)
                fill.lineTo(firstX, size.height)
                fill.close()
            },
        )
        val gradient = Brush.verticalGradient(listOf(color.copy(alpha = 0.14f), color.copy(alpha = 0f)))
        val stroke = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        onDrawBehind {
            drawPath(fill, gradient)
            drawPath(line, color, style = stroke)
        }
    })
}
