package io.weave.client.ui

import io.weave.client.subscription.ExactNodeReview

/** Examined counts unrelated unique nodes too; only grouped origins are searched. */
internal fun ExactNodeReview.Report.participatingOriginCount(): Int = groups.sumOf { it.size }

/** Filter labels inside the already-open duplicate report, never the rest of the node catalogue. */
internal fun filterExactReviewGroups(
    groups: List<List<ExactNodeReview.Origin>>,
    term: String,
    checkActive: () -> Unit,
): List<List<ExactNodeReview.Origin>> = groups.filter { group ->
    checkActive()
    group.any { it.identity?.label?.contains(term, ignoreCase = true) == true }
}
