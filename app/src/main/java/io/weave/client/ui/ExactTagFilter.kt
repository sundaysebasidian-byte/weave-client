package io.weave.client.ui

import io.weave.client.subscription.ExactNodeReview

/** The matching unit is a whole duplicate group, never just one editable origin. */
internal fun filterExactTagGroups(groups: List<List<ExactNodeReview.Origin>>, term: String,
    checkActive: () -> Unit): List<List<ExactNodeReview.Origin>> {
    if (term.isEmpty()) return groups
    val needle = CaseFoldNeedle(term)
    var examined = 0
    return groups.filter { group -> group.any { origin ->
        if (examined++ % 128 == 0) checkActive()
        origin.identity?.label?.let(needle::foundIn) == true
    } }
}
