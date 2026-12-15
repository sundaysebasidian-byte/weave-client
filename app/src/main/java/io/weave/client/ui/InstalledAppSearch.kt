package io.weave.client.ui

import io.weave.client.apps.InstalledApp

internal fun matchingInstalledApps(
    apps: List<InstalledApp>,
    term: String,
    checkActive: () -> Unit,
): List<InstalledApp> {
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

    // Publish a completed selective prefix only. Never retain another near-full catalog.
    @Volatile private var prefix: Pair<String, List<InstalledApp>>? = null

    fun query(term: String): Query = Query(term)

    inner class Query(private val term: String) {
        private val large = apps.size > 512 && term.isNotEmpty()
        // Capture the completed subset once, so the UI's timing and the worker agree about cost.
        private val narrowed = if (large) prefix?.takeIf { term.startsWith(it.first, ignoreCase = true) } else null
        val debounceMillis: Long = if ((narrowed?.second?.size ?: apps.size) <= 512) 0 else 90

        fun run(checkActive: () -> Unit): List<InstalledApp> {
            if (!large) return matchingInstalledApps(apps, term, checkActive)
            val result = if (narrowed != null) {
                if (narrowed.first.length == term.length) narrowed.second
                else matchingInstalledApps(narrowed.second, term, checkActive)
            } else fullSearch(term, checkActive)
            checkActive()
            if (result.size <= apps.size / 4 && !term.last().isHighSurrogate()) prefix = term to result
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
        val keys = folded ?: arrayOfNulls<String>(apps.size * 2).also { result ->
            apps.forEachIndexed { i, app ->
                if (i % 128 == 0) checkActive()
                result[i * 2] = app.label.foldAsciiOrNull()
                result[i * 2 + 1] = app.packageName.foldAsciiOrNull()
            }
            checkActive()
            folded = result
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
