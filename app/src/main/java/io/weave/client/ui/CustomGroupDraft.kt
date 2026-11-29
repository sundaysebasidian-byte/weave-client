package io.weave.client.ui

import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomProxyGroupValidator
import io.weave.client.routing.NodeRef

/** Only the saved strategy and member order describe the live group; fallback order is significant. */
internal fun CustomProxyGroup.matchesDraftExitSelection(draftStrategy: CustomGroupStrategy, draftMembers: Set<NodeRef>): Boolean =
    strategy == draftStrategy && members == draftMembers.toList()

/** An active chain entry is not also an exit member, but an inactive entry reserves nothing. */
internal fun customGroupDraftMembers(
    members: Set<NodeRef>,
    entry: NodeRef?,
    chained: Boolean,
): Set<NodeRef> =
    if (chained && entry != null && entry in members) members - entry else members

/** The result reports immediate validation only; persistence retains its separate error owner. */
internal fun submitCustomGroupDraft(
    draft: CustomProxyGroup,
    accepted: (CustomProxyGroup) -> Unit,
): Result<Unit> {
    val normalized = runCatching { CustomProxyGroupValidator.normalize(draft) }
        .getOrElse { return Result.failure(it) }
    accepted(normalized)
    return Result.success(Unit)
}

/** A selected reference may not be in today's catalog. Keep it until the user unchecks it. */
internal fun unlistedCustomGroupMembers(selected: Set<NodeRef>, catalog: Set<NodeRef>): List<NodeRef> =
    selected.filterNot(catalog::contains)
