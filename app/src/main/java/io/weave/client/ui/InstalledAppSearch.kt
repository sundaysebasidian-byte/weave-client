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
