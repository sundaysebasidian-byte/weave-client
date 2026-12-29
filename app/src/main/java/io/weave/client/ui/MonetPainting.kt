package io.weave.client.ui

import android.content.res.Resources
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.MonetArt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class MonetPainting(
    val art: MonetArt,
    val image: ImageBitmap,
    val dark: Boolean,
    val lighting: MonetLighting,
) {
    val ink = if (dark) MonetArt.nightInk else art.ink
    val darkIcons = !dark && art == MonetArt.POPPY
}

internal val LocalMonetPainting = compositionLocalOf<MonetPainting?> { null }

private val original = IntSize(900, 1950)

internal fun monetDecodeSize(target: IntSize): IntSize {
    val scale = maxOf(target.width / original.width.toDouble(), target.height / original.height.toDouble())
        .coerceIn(0.0, 1.0)
    return IntSize(ceil(original.width * scale).toInt(), ceil(original.height * scale).toInt())
}

internal data class MonetCrop(val offset: IntOffset, val size: IntSize)

internal fun monetCrop(source: IntSize, target: IntSize, position: Float): MonetCrop {
    val scale = minOf(source.width / target.width.toFloat(), source.height / target.height.toFloat())
    val width = (target.width * scale).roundToInt().coerceIn(1, source.width)
    val height = (target.height * scale).roundToInt().coerceIn(1, source.height)
    val top = ((source.height - height) * position.coerceIn(0f, 1f)).roundToInt()
    return MonetCrop(IntOffset((source.width - width) / 2, top), IntSize(width, height))
}

private fun decodePainting(resources: Resources, art: MonetArt, size: IntSize): ImageBitmap? {
    val options = BitmapFactory.Options().apply {
        // Decode at a power of two first, then let the decoder scale the remainder on this worker.
        inSampleSize = 1
        while (original.width / (inSampleSize * 2) >= size.width) inSampleSize *= 2
        inDensity = original.width / inSampleSize
        inTargetDensity = size.width
        inScaled = true
    }
    return try {
        BitmapFactory.decodeResource(resources, art.resource, options)?.asImageBitmap()?.also { it.prepareToDraw() }
    } catch (_: Resources.NotFoundException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

@Composable
private fun rememberPaintingBitmap(art: MonetArt, target: IntSize): ImageBitmap? {
    val resources = LocalResources.current
    val size = monetDecodeSize(target)
    if (size.width == 0 || size.height == 0) return null
    // Key the result as well as the job: changing themes cannot display the previous picture.
    var image by remember(art, size) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(art, size) {
        image = withContext(Dispatchers.IO) { decodePainting(resources, art, size) }
    }
    return image
}

@Composable
internal fun rememberMonetPainting(palette: WeavePalette, dark: Boolean): MonetPainting? {
    val art = MonetArt.forPalette(palette) ?: return null
    val window = LocalWindowInfo.current.containerSize
    if (window.width <= 0 || window.height <= 0) return null
    val image = rememberPaintingBitmap(art, window) ?: return null
    val crop = monetCrop(IntSize(image.width, image.height), window, 0f)
    var lighting by remember(image, crop.size.width) { mutableStateOf<Pair<MonetLighting, MonetLighting>?>(null) }
    LaunchedEffect(image, crop.size.width) {
        lighting = withContext(Dispatchers.Default) {
            fun sample(night: Boolean) = MonetLighting.sample(art, night, image.width, image.height, crop.size.width) { y, row ->
                image.readPixels(row, startY = y, height = 1)
            }
            try {
                sample(false) to sample(true)
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }
    val levels = lighting ?: return null
    return remember(art, image, dark, levels) {
        MonetPainting(art, image, dark, if (dark) levels.second else levels.first)
    }
}

private fun DrawScope.paintCover(image: ImageBitmap, position: Float, shade: Float) {
    val target = IntSize(size.width.roundToInt(), size.height.roundToInt())
    if (target.width <= 0 || target.height <= 0) return
    val crop = monetCrop(IntSize(image.width, image.height), target, position)
    drawImage(image, crop.offset, crop.size, IntOffset.Zero, target)
    if (shade > 0f) drawRect(Color.Black.copy(alpha = shade))
}

@Composable
internal fun MonetPreview(art: MonetArt, dark: Boolean, size: IntSize, modifier: Modifier) {
    val image = rememberPaintingBitmap(art, size) ?: return
    Spacer(modifier.drawWithCache {
        onDrawBehind { paintCover(image, art.previewPosition, if (dark) 0.28f else 0f) }
    })
}

/** The active tab owns the list, the edge-to-edge background owns the status bar. */
internal class MonetListHeader(val includesStatusBar: Boolean) {
    var state by mutableStateOf<LazyListState?>(null)

    fun expandedHeight(status: Int): Int {
        val info = state?.layoutInfo ?: return 0
        val first = info.visibleItemsInfo.firstOrNull()?.takeIf { it.index == 0 } ?: return 0
        val inset = if (includesStatusBar) status else 0
        return (info.beforeContentPadding + first.size - inset).coerceAtLeast(0)
    }

    fun offset(): Int {
        val first = state?.layoutInfo?.visibleItemsInfo?.firstOrNull() ?: return 0
        return if (first.index == 0) -first.offset else 0
    }
}

internal val LocalMonetListHeader = compositionLocalOf<MonetListHeader?> { null }

@Composable
internal fun BindMonetHeader(state: LazyListState?) {
    val header = LocalMonetListHeader.current ?: return
    DisposableEffect(header, state) {
        header.state = state
        onDispose { header.state = null }
    }
}

@Composable
internal fun Modifier.monetActionPaper(): Modifier =
    if (LocalMonetPainting.current == null) this else background(MaterialTheme.colorScheme.surface, CircleShape)

@Composable
internal fun MonetAtmosphere(
    modifier: Modifier = Modifier,
    home: Boolean = false,
    headerHeight: Dp = 64.dp,
    homeTitleHeight: () -> Int = { 0 },
    listHeader: MonetListHeader? = null,
    smallText: Boolean = false,
    fadeHeight: Dp = 48.dp,
    behindStatusBar: Boolean = true,
) {
    val canvas = MaterialTheme.colorScheme.background
    val painting = LocalMonetPainting.current
    if (painting == null) {
        Spacer(modifier.background(canvas))
        return
    }
    // Full-screen dialogs manage their own window and must not change the activity behind them.
    if (LocalView.current.parent !is androidx.compose.ui.window.DialogWindowProvider) PaintingStatusIcons(painting)
    val status = if (behindStatusBar) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 0.dp
    val density = LocalDensity.current
    val expanded by remember(listHeader, density, status, headerHeight) {
        derivedStateOf {
            if (listHeader == null) headerHeight else with(density) { listHeader.expandedHeight(status.roundToPx()).toDp() }
        }
    }
    val offset by remember(listHeader) { derivedStateOf { listHeader?.offset() ?: 0 } }
    val tag = if (home) "monet-home" else "monet-header"
    Box(modifier.background(canvas)) {
        // Only the short strip changes as a title scrolls away. The list and paper are separate layers.
        val area = if (home) Modifier.matchParentSize() else Modifier.fillMaxWidth().height(status + expanded + fadeHeight)
        Spacer(area.testTag(tag).graphicsLayer().drawWithCache {
            val top = status.roundToPx().toFloat()
            val textBottom = if (home) top + WeaveUiTokens.screenTop.toPx() + homeTitleHeight() else top + expanded.roundToPx()
            val source = IntSize(painting.image.width, painting.image.height)
            val target = IntSize(size.width.roundToInt(), size.height.roundToInt())
            if (target.width <= 0 || target.height <= 0) return@drawWithCache onDrawBehind {}
            val crop = monetCrop(source, target, 0f)
            val depth = textBottom / size.height * crop.size.height / source.height
            val alpha = painting.lighting.alpha(depth, smallText, home)
            val shade = painting.art.glaze(painting.dark).copy(alpha = alpha / 255f)
            val start = if (home) textBottom else (textBottom - offset).coerceAtLeast(top)
            val end = if (home) {
                maxOf(size.height * 0.46f, start + 80.dp.toPx())
            } else {
                // Use whole pixels for both the image edge and the last opaque gradient stop.
                minOf(size.height, start + minOf(fadeHeight.roundToPx().toFloat(), start - top))
            }
            val height = if (home) size.height else end
            val fade = if (home) {
                Brush.verticalGradient(listOf(shade, shade.copy(alpha = 0f)), startY = start, endY = end)
            } else {
                Brush.verticalGradient(
                    0f to canvas.copy(alpha = 0f), 0.25f to canvas.copy(alpha = 0.16f),
                    0.75f to canvas.copy(alpha = 0.84f), 1f to canvas,
                    startY = start, endY = end.coerceAtLeast(start + 1f),
                )
            }
            onDrawBehind {
                if (height <= 0f) return@onDrawBehind
                inset(0f, 0f, 0f, size.height - height) {
                    paintCover(painting.image, 0f, if (painting.dark) 0.5f else 0f)
                    if (!home) drawRect(shade)
                    drawRect(fade)
                }
            }
        })
    }
}

@Composable
private fun PaintingStatusIcons(painting: MonetPainting) {
    val view = LocalView.current
    DisposableEffect(view, painting) {
        val window = generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val previous = bars?.isAppearanceLightStatusBars
        bars?.isAppearanceLightStatusBars = painting.darkIcons
        onDispose { if (previous != null) bars.isAppearanceLightStatusBars = previous }
    }
}

@Composable
internal fun MonetSheetHeader(painting: MonetPainting, modifier: Modifier) {
    val paper = if (isGraphite()) Graphite.floating else MaterialTheme.colorScheme.surface
    Spacer(modifier.drawWithCache {
        val fade = Brush.verticalGradient(0.62f to paper.copy(alpha = 0f), 1f to paper)
        onDrawBehind {
            paintCover(painting.image, 0.42f, if (painting.dark) 0.5f else 0f)
            drawRect(fade)
        }
    })
}
