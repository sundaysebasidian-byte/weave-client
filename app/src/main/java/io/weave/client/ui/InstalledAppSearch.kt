package io.weave.client.ui

import io.weave.client.apps.InstalledApp

internal fun matchingInstalledApps(
    apps: List<InstalledApp>,
    term: String,
    checkActive: () -> Unit,
): List<InstalledApp> {
    // Clearing a broad query returns every row. Reserve the exact output capacity
    // without changing iteration, cancellation cadence or the detached result list.
    if (term.isEmpty() && apps.size >= 128) {
        return apps.filterIndexedTo(ArrayList(apps.size)) { index, _ ->
            if (index % 128 == 0) checkActive()
            true
        }
    }
    val needle = CaseFoldNeedle(term)
    return apps.filterIndexed { index, app ->
        if (index % 128 == 0) checkActive()
        needle.foundIn(app.label) || needle.foundIn(app.packageName)
    }
}

/**
 * Catalog-scoped acceleration for repeated queries on large app lists. Never normalize Unicode
 * for a substring comparison: JVM ignoreCase has length-preserving semantics, unlike lowercase().
 */
internal class InstalledAppSearch(private val apps: List<InstalledApp>) {
    @Volatile private var folded: Array<String?>? = null
    @Volatile private var hasSearched = false
    private val foldedLock = Any()

    // Keep the previous selective prefix when refining a search, so backspace can widen it again.
    private class Hit(val term: String, val rows: List<InstalledApp>)
    @Volatile private var recent = emptyList<Hit>()

    fun query(term: String): Query = Query(term)

    inner class Query(private val term: String) {
        private val large = apps.size > 512 && term.isNotEmpty()
        // Capture the completed subset once, so the UI's timing and the worker agree about cost.
        private val prefix = if (!large) null else recent.firstOrNull {
            term.startsWith(it.term, ignoreCase = true)
        }
        val cached = prefix?.takeIf { it.term.length == term.length }?.rows
        val debounceMillis = if (cached != null || (prefix?.rows ?: apps).size <= 512) 0L else 90L

        fun run(checkActive: () -> Unit): List<InstalledApp> {
            if (!large) return matchingInstalledApps(apps, term, checkActive)
            val result = when {
                cached != null -> cached
                prefix != null -> matchingInstalledApps(prefix.rows, term, checkActive)
                else -> fullSearch(term, checkActive)
            }
            checkActive()
            if (cached == null && result.size <= minOf(apps.size / 4, 2048) && !term.last().isHighSurrogate()) {
                // Longest first. Unrelated queries drop both old entries.
                recent = listOfNotNull(Hit(term, result), prefix)
            }
            return result
        }
    }

    private fun fullSearch(term: String, checkActive: () -> Unit): List<InstalledApp> {
        val needle = term.foldAsciiOrNull() ?: return matchingInstalledApps(apps, term, checkActive)
        if (!hasSearched) {
            hasSearched = true
            return matchingInstalledApps(apps, term, checkActive)
        }
        // Completed arrays are immutable. A cancelled build publishes nothing and takes no lock.
        // Several query workers can arrive here after the first broad search. Publish one
        // completed index under a short lock instead of allowing concurrent workers to build
        // the same O(n) folded catalog twice. Cancellation still releases the lock and leaves
        // no partial index visible.
        val keys = folded ?: synchronized(foldedLock) {
            folded ?: arrayOfNulls<String>(apps.size * 2).also { result ->
                apps.forEachIndexed { i, app ->
                    if (i % 128 == 0) checkActive()
                    result[i * 2] = app.label.foldAsciiOrNull()
                    result[i * 2 + 1] = app.packageName.foldAsciiOrNull()
                }
                checkActive()
                folded = result
            }
        }
        // Unicode labels cannot be lowercased ahead of time; fold the ASCII query once instead.
        val fallback = CaseFoldNeedle(term)
        return apps.filterIndexed { i, app ->
            if (i % 128 == 0) checkActive()
            (keys[i * 2]?.contains(needle) ?: fallback.foundIn(app.label)) ||
                (keys[i * 2 + 1]?.contains(needle) ?: fallback.foundIn(app.packageName))
        }
    }
}

private fun String.foldAsciiOrNull(): String? {
    var uppercase = false
    for (ch in this) {
        if (ch.code > 127) return null
        if (ch in 'A'..'Z') uppercase = true
    }
    return if (uppercase) lowercase(java.util.Locale.ROOT) else this
}
