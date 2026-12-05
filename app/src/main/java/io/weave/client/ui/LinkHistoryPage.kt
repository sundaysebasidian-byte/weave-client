package io.weave.client.ui

internal const val LINK_HISTORY_PAGE_SIZE = 8

/** Return a reverse view of only the selected page, without copying the remaining history. */
internal fun <T> newestLinkHistoryPage(rows: List<T>, page: Int): List<T> {
    if (rows.isEmpty()) return emptyList()
    val end = rows.size - page.coerceIn(0, rows.lastIndex / LINK_HISTORY_PAGE_SIZE) * LINK_HISTORY_PAGE_SIZE
    return rows.subList((end - LINK_HISTORY_PAGE_SIZE).coerceAtLeast(0), end).asReversed()
}
