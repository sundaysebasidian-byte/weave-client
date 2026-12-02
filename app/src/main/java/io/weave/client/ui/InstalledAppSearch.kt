package io.weave.client.ui

import io.weave.client.apps.InstalledApp

internal fun matchingInstalledApps(
    apps: List<InstalledApp>,
    term: String,
    checkActive: () -> Unit,
): List<InstalledApp> = apps.filterIndexed { index, app ->
    if (index % 128 == 0) checkActive()
    app.label.contains(term, ignoreCase = true) || app.packageName.contains(term, ignoreCase = true)
}

/**
 * Catalog-scoped acceleration for repeated queries on large app lists. Never normalize Unicode
 * for a substring comparison: JVM ignoreCase has length-preserving semantics, unlike lowercase().
 */
internal class InstalledAppSearch(private val apps: List<InstalledApp>) {
    @Volatile private var folded: Array<String?>? = null
    @Volatile private var hasSearched = false

    fun matching(term: String, checkActive: () -> Unit): List<InstalledApp> {
        if (apps.size <= 512 || term.isEmpty()) return matchingInstalledApps(apps, term, checkActive)
        val needle = term.foldAsciiOrNull() ?: return matchingInstalledApps(apps, term, checkActive)
        // A one-off search should not allocate or retain an index.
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
        return apps.filterIndexed { i, app ->
            if (i % 128 == 0) checkActive()
            (keys[i * 2]?.contains(needle) ?: app.label.contains(term, ignoreCase = true)) ||
                (keys[i * 2 + 1]?.contains(needle) ?: app.packageName.contains(term, ignoreCase = true))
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
