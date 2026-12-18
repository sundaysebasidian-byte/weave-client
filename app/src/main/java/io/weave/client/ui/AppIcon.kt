package io.weave.client.ui

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import io.weave.client.apps.InstalledApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Rendered launcher icons and negative missing markers, keyed by package and pixel size. */
private val appIcons = RouteIconCache()

internal fun releaseRouteIcons() = appIcons.evictAll()

// Rendered by loadPickerIcon into an ARGB_8888 software bitmap at <= 160px.
// Also charge a minimum per entry so absent/tiny icons cannot fill the process heap with keys.
internal class RouteIconCache : LruCache<String, Any>(2 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Any): Int {
        val image = when (value) {
            is RouteIconArtwork -> value.image
            is ImageBitmap -> value
            else -> null
        }
        val pixels = if (image != null) image.width * image.height * 4 else 0
        return maxOf(pixels, (2 * 1024 * 1024 + 95) / 96)
    }
}
private object MissingAppIcon
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val appIconDispatcher = Dispatchers.IO.limitedParallelism(2)

/**
 * The installed app's own icon at [size], read off the main thread. Null while loading and for a
 * package that is gone or hidden from this app, so callers keep their monogram as the fallback.
 */
@Composable
internal fun rememberAppIcon(packageName: String, size: Dp): ImageBitmap? =
    rememberRouteIconArtwork(packageName, size)?.image

@Composable
internal fun rememberRouteIconArtwork(packageName: String, size: Dp): RouteIconArtwork? {
    val context = LocalContext.current.applicationContext
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceIn(1, 160)
    val cacheKey = remember(packageName, px) { "$packageName@$px" }
    val cached = remember(cacheKey) { appIcons.get(cacheKey) }
    if (cached != null) return cached as? RouteIconArtwork
    // A new package/size must not show the previous key's image while loading.
    return key(cacheKey) {
        val icon by produceState<RouteIconArtwork?>(null) {
            // A sibling may have finished loading since the composition cache miss.
            val hit = appIcons.get(cacheKey)
            if (hit != null) {
                value = hit as? RouteIconArtwork
                return@produceState
            }
            val loaded = withContext(appIconDispatcher) { renderAppIcon(context, packageName, px) }
            appIcons.put(cacheKey, loaded ?: MissingAppIcon)
            value = loaded
        }
        icon
    }
}

private fun renderAppIcon(context: Context, packageName: String, px: Int): RouteIconArtwork? =
    loadRouteIconArtwork(context.packageManager, InstalledApp(packageName, label = "", monogram = "", tint = 0L), px)
