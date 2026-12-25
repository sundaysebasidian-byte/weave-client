package io.weave.client.ui

import android.content.res.Resources
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.domain.SkippedNodeNotice
import io.weave.client.subscription.subscriptionNameOr
import io.weave.client.subscription.SubscriptionImportCounts
import io.weave.client.subscription.convert.SkipReason

internal fun SkippedNodeNotice.text(resources: Resources): String = subscription.let { name ->
    if (name == null) resources.getString(R.string.skipped_connected, summary)
    else resources.getString(R.string.skipped_imported, name.subscriptionNameOr(resources.getString(R.string.unnamed_subscription)), summary)
}

/** What an import left out and why; nothing when every node was usable. */
@Composable
internal fun SkippedNodesText(counts: SubscriptionImportCounts) {
    if (counts.skippedTotal == 0) return
    val reasons = counts.skipped.map { (reason, count) -> "${stringResource(reason.label)} $count" }
    Text(
        "${stringResource(R.string.skipped_total, counts.skippedTotal)} · ${reasons.joinToString(" · ")}",
        translate = false,
        modifier = Modifier.testTag("skipped-nodes"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private val SkipReason.label: Int
    get() = when (this) {
        SkipReason.MALFORMED -> R.string.skipped_malformed
        SkipReason.PROTOCOL -> R.string.skipped_protocol
        SkipReason.INCOMPLETE -> R.string.skipped_incomplete
        SkipReason.OPTION -> R.string.skipped_option
    }
