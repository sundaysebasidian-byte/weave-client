package io.weave.client.ui

/** Leave visible space for the data even if a compact pane cannot afford the normal gaps. */
internal fun chartGap(width: Float, count: Int, preferred: Float): Float =
    if (count <= 1) 0f else minOf(preferred, width / (2f * count - 1f))
