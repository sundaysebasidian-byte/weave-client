package io.weave.client.ui

import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.PickerIconCache
import kotlinx.coroutines.Dispatchers
import kotlin.math.roundToInt

@Composable
internal fun rememberPickerIcons(): PickerIconCache<InstalledApp, RouteIconArtwork> {
    val manager = LocalContext.current.packageManager
    val size = with(LocalDensity.current) { 48.dp.roundToPx() }.coerceIn(1, 144)
    return remember(manager, size) {
        // At most 2 concurrent reads; 64 ARGB thumbnails (a screen and a half of the grid), at most
        // 5.1 MiB of cached pixels.
        PickerIconCache(64, Dispatchers.IO.limitedParallelism(2)) { app: InstalledApp ->
            loadRouteIconArtwork(manager, app, size)
        }
    }
}

/** Use the launcher activity (including aliases), falling back to application info for a known hidden entry. */
internal fun loadPickerIcon(manager: PackageManager, app: InstalledApp, size: Int): ImageBitmap? =
    try {
        val drawable = app.launcherActivity?.let {
            try {
                manager.getActivityIcon(ComponentName(app.packageName, it))
            } catch (_: PackageManager.NameNotFoundException) {
                // The launcher entry can change while its application is still installed.
                null
            }
        } ?: manager.getApplicationIcon(app.packageName)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val width = drawable.intrinsicWidth
        val height = drawable.intrinsicHeight
        val scale = size.toFloat() / maxOf(width, height, 1)
        val w = if (width > 0 && height > 0) (width * scale).roundToInt().coerceIn(1, size) else size
        val h = if (width > 0 && height > 0) (height * scale).roundToInt().coerceIn(1, size) else size
        val left = (size - w) / 2
        val top = (size - h) / 2
        drawable.setBounds(left, top, left + w, top + h)
        drawable.draw(Canvas(bitmap))
        bitmap.asImageBitmap()
    } catch (_: PackageManager.NameNotFoundException) {
        null // The app may have been uninstalled since the list was opened.
    } catch (_: Resources.NotFoundException) {
        null
    } catch (_: IllegalArgumentException) {
        // A hardware-only vendor icon cannot be drawn on our bounded software canvas.
        null
    } catch (_: SecurityException) {
        null
    }

internal data class RouteIconArtwork(val image: ImageBitmap, val matte: RouteIconLegibility.Matte)

/** Analyse a small grid of the original software pixels on the same worker that renders them. */
internal fun loadRouteIconArtwork(manager: PackageManager, app: InstalledApp, size: Int): RouteIconArtwork? {
    return loadPickerIcon(manager, app, size)?.let(::legibleRouteIconArtwork)
}

internal fun legibleRouteIconArtwork(image: ImageBitmap): RouteIconArtwork? {
    val bitmap = image.asAndroidBitmap()
    var samples = RouteIconLegibility.Samples()
    val columns = minOf(12, bitmap.width)
    val rows = minOf(12, bitmap.height)
    for (y in 0 until rows) for (x in 0 until columns) {
        samples.add(bitmap.getPixel(
            (2 * x + 1) * bitmap.width / (2 * columns),
            (2 * y + 1) * bitmap.height / (2 * rows),
        ))
    }
    if ((columns < bitmap.width || rows < bitmap.height) && samples.isSparse()) {
        // Thin strokes can miss the grid even when a different stroke hits it. Rescan from
        // scratch, with one row of memory, so the grid hits are not counted twice.
        samples = RouteIconLegibility.Samples()
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (pixel in row) samples.add(pixel)
        }
    }
    val matte = samples.matte()
    return if (matte == RouteIconLegibility.Matte.MISSING) null else RouteIconArtwork(image, matte)
}

@Composable
internal fun RouteAppBadge(
    artwork: RouteIconArtwork?,
    monogram: String,
    tint: Long,
    size: Dp,
    imageSize: Dp,
    radius: Dp,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val shape = RoundedCornerShape(radius)
    val badge = if (artwork == null) appBadgeColors(tint) else null
    val backdrop = when (artwork?.matte) {
        RouteIconLegibility.Matte.LIGHT -> Color(RouteIconLegibility.LIGHT_MATTE)
        RouteIconLegibility.Matte.DARK -> Color(RouteIconLegibility.DARK_MATTE)
        RouteIconLegibility.Matte.MID -> Color(RouteIconLegibility.MID_MATTE)
        RouteIconLegibility.Matte.PLATE -> Color.Transparent
        RouteIconLegibility.Matte.THEME -> MaterialTheme.colorScheme.surfaceVariant
        else -> requireNotNull(badge).background
    }
    val frame = modifier.size(size).clearAndSetSemantics {}.clip(shape).background(backdrop)
    val plate = artwork?.matte == RouteIconLegibility.Matte.PLATE
    val outlined = if (compact || artwork == null || plate) frame else
        frame.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f), shape)
    Box(outlined, contentAlignment = Alignment.Center) {
        if (artwork != null) {
            Image(artwork.image, contentDescription = null, modifier = Modifier.size(if (plate) size else imageSize))
        } else {
            Text(
                monogram, color = requireNotNull(badge).content,
                fontWeight = if (compact) FontWeight.Bold else FontWeight.ExtraBold,
                fontSize = if (compact) 12.sp else 13.sp, maxLines = 1, translate = false,
            )
        }
    }
}

@Composable
internal fun PickerAppIcon(
    app: InstalledApp, icons: PickerIconCache<InstalledApp, RouteIconArtwork>, size: Dp = 42.dp,
) {
    var artwork by remember(app, icons) { mutableStateOf(icons.cachedImage(app)) }
    if (artwork == null) LaunchedEffect(app, icons) { artwork = icons.get(app) }
    RouteAppBadge(artwork, app.monogram, app.tint, size, size - 4.dp, size * 0.31f)
}
