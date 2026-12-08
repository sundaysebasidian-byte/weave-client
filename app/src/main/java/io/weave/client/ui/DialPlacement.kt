package io.weave.client.ui

internal data class DialPlacement(val x: Int, val y: Int, val width: Int, val height: Int)

/** Keep some breathing room in ordinary windows, but never reserve more space than exists.
 * At large font scales the compact radio list can scroll within the returned height.
 */
internal fun placeModeDial(
    windowWidth: Int, windowHeight: Int, anchorTop: Int, width: Int, height: Int,
    margin: Int, lift: Int, rtl: Boolean,
): DialPlacement {
    val mx = minOf(margin, windowWidth / 4)
    val my = minOf(margin, windowHeight / 4)
    val w = minOf(width, windowWidth - 2 * mx)
    val h = minOf(height, windowHeight - 2 * my)
    return DialPlacement(if (rtl) mx else windowWidth - mx - w,
        (anchorTop - lift - h).coerceIn(my, windowHeight - h - my), w, h)
}
