package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.domain.Subscription
import io.weave.client.subscription.UNNAMED_SUBSCRIPTION
import io.weave.client.subscription.sortedByFoldedName
import io.weave.client.subscription.subscriptionNameOr

@Composable
internal fun subscriptionDisplayName(name: String): String =
    name.subscriptionNameOr(localizedContentDescription(UNNAMED_SUBSCRIPTION))

// Keep the localized projection out of the editor, encrypted store and transfer identity.
@Composable
internal fun AppViewModel.displaySubscriptions(): List<Subscription> {
    val rows by subscriptions.collectAsStateWithLifecycle()
    val unnamed = localizedContentDescription(UNNAMED_SUBSCRIPTION)
    return remember(rows, unnamed) {
        val named = rows.withDisplayNames(unnamed)
        if (named.any { it.position != null }) named.sortedBy { it.position ?: Int.MAX_VALUE } else named
    }
}

internal fun List<Subscription>.withDisplayNames(unnamed: String): List<Subscription> {
    if (none { it.name.isBlank() || it.name == UNNAMED_SUBSCRIPTION }) return this
    return map { row ->
        val name = row.name.subscriptionNameOr(unnamed)
        if (row.name == name) row else row.copy(name = name)
    }.sortedByFoldedName { it.name }
}
