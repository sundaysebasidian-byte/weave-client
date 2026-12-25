package io.weave.client.routing

import io.weave.client.core.engine.TailscaleState
import android.content.Context
import io.weave.client.data.AppRouteStore
import io.weave.client.data.ProfileStorage
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.AppRoute
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteReferenceSanitizer
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.hasLiveSubscriptionExit
import io.weave.client.domain.liveGroupNames
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionDeletionReconciler
import io.weave.client.subscription.SubscriptionRepository

/** The IO owner for group edits, subscription pruning and cross-process profile observations. */
internal class GroupProfileStore(
    private val context: Context,
    private val subscriptions: SubscriptionRepository,
    private val groups: CustomProxyGroupStore = CustomProxyGroupStore(context),
    private val routes: AppRouteStore = AppRouteStore(context),
    private val settings: RuntimeSettingsStore = RuntimeSettingsStore(context),
) {
    data class Snapshot(
        val epoch: String,
        val groups: List<CustomProxyGroup>,
        val subscriptions: List<Subscription>,
        val nodes: List<ProxyNode>,
        val routes: List<AppRoute>,
        val defaultTarget: RouteTarget?,
    )

    data class SubscriptionDeletion(
        val name: String,
        val profile: Snapshot,
        val favorites: Set<String>,
        val missingRequiredProxy: Boolean,
        val undo: Undo,
    )

    class References(val groups: List<CustomProxyGroup>, val routes: List<AppRoute>, val target: RouteTarget?,
        val favorites: Set<String>)

    class Undo(val epoch: String, val deleted: io.weave.client.subscription.SubscriptionSecretStore.Deleted,
        val before: References, val after: References)

    fun undoDelete(undo: Undo) = ProfileStorage.editProfile(context, undo.epoch) {
        val after = undo.after
        check(groups.snapshot() == after.groups && routes.snapshot() == after.routes &&
            settings.defaultRouteTarget() == after.target) { "本机配置已变化，请关闭后重新编辑" }
        val before = undo.before
        subscriptions.restoreDeleted(undo.deleted)
        if (before.groups != after.groups) groups.save(before.groups)
        if (before.routes != after.routes) routes.save(before.routes)
        if (before.target != after.target) {
            before.target?.let(settings::setDefaultRouteTarget) ?: settings.clearDefaultRouteTarget()
        }
        val favorites = settings.favoriteNodeIds() + (before.favorites - after.favorites)
        settings.setFavoriteNodeIds(favorites)
        check(settings.favoriteNodeIds() == favorites) { "未能保存" }
        readLocked() to favorites
    }

    /** Startup and UI reads may present an unavailable exit, but never rewrite saved assignments
     * from best-effort subscription/node metadata. Confirmed profile edits reconcile separately. */
    fun read(): Snapshot = ProfileStorage.access(context) { readLocked() }

    fun change(epoch: String, id: String, previous: CustomProxyGroup?, replacement: CustomProxyGroup?): Snapshot =
        ProfileStorage.editGroupProfile(context, epoch) {
            require(replacement == null || replacement.id == id)
            val current = groups.snapshot()
            check(current.firstOrNull { it.id == id } == previous) { "本机配置已变化，请关闭后重新编辑" }
            val prepared = replacement?.let(CustomProxyGroupValidator::normalize)
            val changed = applyGroupEdit(current, id, prepared)
            val catalog = subscriptions.loadSnapshot()
            if (prepared == null && changed.any { id in it.childGroups }) {
                throw IllegalArgumentException(context.getString(io.weave.client.R.string.advanced_group_in_use))
            }
            if (prepared != null && changed.any(CustomProxyGroup::advanced)) {
                val graph = groupGraph(changed, catalog.second, catalog.first.filter { it.hasRuntimePayload }.mapTo(hashSetOf()) { it.id })
                require(graph.resolve(prepared.id) != null) { context.getString(io.weave.client.R.string.advanced_group_invalid) }
                // Editing a child may also push a previously valid parent beyond the depth/member limit.
                val ancestors = mutableSetOf(prepared.id)
                repeat(changed.size) { changed.filter { g -> g.childGroups.any(ancestors::contains) }.forEach { ancestors += it.id } }
                require(ancestors.all { graph.resolve(it) != null }) { context.getString(io.weave.client.R.string.advanced_group_invalid) }
            }
            if (prepared != null) {
                val missing = prepared.nodeRefs
                    .groupBy({ it.subscriptionId }, { it.nodeId })
                    .mapValues { (_, ids) -> ids.toMutableSet() }
                val usable = catalog.first.asSequence().filter { it.hasRuntimePayload }.map { it.id }.toSet()
                catalog.second.forEach { node ->
                    if (node.subscriptionId in usable) missing[node.subscriptionId]?.remove(node.id)
                }
                require(missing.values.all { it.isEmpty() }) { "策略组引用的节点已不存在" }
            }
            if (changed != current) groups.save(changed)
            val saved = routes.snapshot()
            readLocked(saved, changed, catalog).also { if (it.routes != saved) routes.save(it.routes) }
        }

    /** Single store commits are atomic already; combine live read and write under the profile lock. */
    fun changeRoutes(epoch: String, edit: (Snapshot) -> List<AppRoute>): Snapshot? =
        ProfileStorage.withCurrentEpoch(context, epoch) {
            val saved = routes.snapshot()
            val current = readLocked(selectedRoutes = saved)
            val next = edit(current)
            if (next == current.routes) return@withCurrentEpoch null
            val liveGroups = liveGroupNames(current.groups, current.subscriptions, current.nodes)
            val checked = RouteReferenceSanitizer.routes(
                next, current.subscriptions, current.nodes, liveGroups,
            )
            if (checked != saved) routes.save(checked)
            current.copy(routes = checked)
        }

    fun changeDefault(epoch: String, target: RouteTarget): Snapshot =
        ProfileStorage.withCurrentEpoch(context, epoch) {
            val current = readLocked()
            val liveGroups = liveGroupNames(current.groups, current.subscriptions, current.nodes)
            val available = if (target.kind == RouteKind.GROUP) target.groupId in liveGroups
            else target.hasLiveSubscriptionExit(current.subscriptions, current.nodes)
            require(available) {
                "本机配置已变化，请关闭后重新编辑"
            }
            val presented = RouteReferenceSanitizer.defaultTarget(
                target, current.subscriptions, current.nodes, liveGroups,
            )
            val committed = current.copy(defaultTarget = presented)
            settings.setDefaultRouteTarget(target)
            // No unrelated reads after the write. Returning failure here would falsely tell the UI
            // to retry a choice that may already be durable.
            committed
        }

    /** Refresh labels/removed node references from the live profile, not cached UI rows. */
    fun refreshReferences(epoch: String): Snapshot =
        ProfileStorage.withCurrentEpoch(context, epoch) {
            val saved = routes.snapshot()
            readLocked(saved).also { if (it.routes != saved) routes.save(it.routes) }
        }

    fun deleteSubscription(epoch: String, id: String) = ProfileStorage.editProfile(context, epoch) {
        val captured = subscriptions.captureDeleted(id)
        val deleted = subscriptions.deleteLocal(id)
        check(captured.files.keys.none { it.exists() }) { "订阅删除失败" }
        TailscaleState.forget(context, id)
        val current = groups.snapshot()
        val pruned = current.mapNotNull { group ->
            // Do not silently bypass a configured hop or lower the chain's privacy guarantees.
            if (group.forwardingHops.any { it.subscriptionId == id }) return@mapNotNull null
            if (group.advanced) return@mapNotNull group.takeUnless { it.memberFilter?.subscriptionId == id }
            group.copy(members = group.members.filterNot { it.subscriptionId == id }).takeIf { it.members.isNotEmpty() }
        }
        // Remove parents with a now-deleted child rather than silently routing around that child.
        var surviving = pruned
        repeat(current.size) {
            val ids = surviving.mapTo(hashSetOf()) { it.id }
            surviving = surviving.filter { g -> g.childGroups.all(ids::contains) }
        }
        if (surviving != current) groups.save(surviving)
        val defaultTarget = settings.defaultRouteTarget()
        val catalog = subscriptions.loadSnapshot()
        val saved = routes.snapshot()
        val reconciled = SubscriptionDeletionReconciler.reconcile(id, saved, defaultTarget, catalog.first)
        if (reconciled.defaultTarget != defaultTarget) {
            reconciled.defaultTarget?.let(settings::setDefaultRouteTarget) ?: settings.clearDefaultRouteTarget()
        }
        val favorites = settings.favoriteNodeIds()
        val retainedFavorites = favorites.filterNot { it.startsWith("$id/") }.toSet()
        if (retainedFavorites != favorites) settings.setFavoriteNodeIds(retainedFavorites)
        val profile = readLocked(reconciled.routes, surviving, catalog)
            .also { if (it.routes != saved) routes.save(it.routes) }
        val missingRequiredProxy = profile.subscriptions.none { it.hasRuntimePayload } &&
            settings.routingMode() != RoutingMode.DIRECT && profile.defaultTarget?.kind != RouteKind.DIRECT
        // Invalidate the previous session atomically even if Android rejects delivery to :vpn.
        if (missingRequiredProxy) settings.setResumableConnection(false)
        SubscriptionDeletion(deleted.name, profile, retainedFavorites, missingRequiredProxy,
            Undo(epoch, captured, References(current, saved, defaultTarget, favorites),
                References(surviving, routes.snapshot(), settings.defaultRouteTarget(), retainedFavorites)))
    }

    private fun readLocked(
        selectedRoutes: List<AppRoute> = routes.snapshot(),
        savedGroups: List<CustomProxyGroup> = groups.snapshot(),
        catalog: Pair<List<Subscription>, List<ProxyNode>> = subscriptions.loadSnapshot(),
    ): Snapshot {
        val (subscribers, nodes) = catalog
        val names = liveGroupNames(savedGroups, subscribers, nodes)
        return Snapshot(
            ProfileStorage.restoreEpoch(context), savedGroups, subscribers, nodes,
            RouteReferenceSanitizer.routes(selectedRoutes, subscribers, nodes, names),
            RouteReferenceSanitizer.defaultTarget(settings.defaultRouteTarget(), subscribers, nodes, names),
        )
    }
}

/** Edits keep their position in the settings list; only a new group goes at the end. */
internal fun applyGroupEdit(
    groups: List<CustomProxyGroup>,
    id: String,
    replacement: CustomProxyGroup?,
): List<CustomProxyGroup> = when {
    replacement == null -> groups.filterNot { it.id == id }
    groups.none { it.id == id } -> groups + replacement
    else -> groups.map { if (it.id == id) replacement else it }
}
