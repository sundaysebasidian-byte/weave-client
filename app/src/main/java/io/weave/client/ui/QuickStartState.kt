package io.weave.client.ui

import io.weave.client.domain.Subscription
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.CustomProxyGroup

internal enum class QuickStartStep { IMPORT, NODE, CONNECT }
internal enum class QuickStartAction { NONE, IMPORT, NODE, CONNECT }

/** UI-only progress; opening or advancing a step never requests a permission or starts a VPN. */
internal data class QuickStartState(
    val visible: Boolean = false,
    val step: QuickStartStep = QuickStartStep.IMPORT,
    val action: QuickStartAction = QuickStartAction.NONE,
) {
    fun open() = QuickStartState(visible = true)
    fun dismiss() = copy(visible = false, action = QuickStartAction.NONE)
    fun back(): QuickStartState = when (step) {
        QuickStartStep.IMPORT -> dismiss()
        QuickStartStep.NODE -> copy(step = QuickStartStep.IMPORT, action = QuickStartAction.NONE)
        QuickStartStep.CONNECT -> copy(step = QuickStartStep.NODE, action = QuickStartAction.NONE)
    }
    fun next(hasNodes: Boolean, hasProxyTarget: Boolean): QuickStartState {
        if (!visible || action != QuickStartAction.NONE) return this
        return when (step) {
            QuickStartStep.IMPORT -> if (hasNodes) copy(step = QuickStartStep.NODE) else this
            QuickStartStep.NODE -> if (hasNodes && hasProxyTarget) copy(step = QuickStartStep.CONNECT) else this
            QuickStartStep.CONNECT -> this
        }
    }
    fun beginAction(requested: QuickStartAction): QuickStartState {
        if (!visible || action != QuickStartAction.NONE || requested == QuickStartAction.NONE) return this
        val expected = when (step) {
            QuickStartStep.IMPORT -> QuickStartAction.IMPORT
            QuickStartStep.NODE -> QuickStartAction.NODE
            QuickStartStep.CONNECT -> QuickStartAction.CONNECT
        }
        return if (requested == expected) copy(action = requested) else this
    }
    fun cancelAction() = copy(action = QuickStartAction.NONE)
    fun afterConnectionProgress(runtimeChanged: Boolean, resumed: Boolean): QuickStartState =
        if (action == QuickStartAction.CONNECT && (runtimeChanged || resumed)) cancelAction() else this
    inline fun imported(hasNodes: () -> Boolean): QuickStartState =
        if (visible && action == QuickStartAction.IMPORT) copy(
            step = if (hasNodes()) QuickStartStep.NODE else QuickStartStep.IMPORT,
            action = QuickStartAction.NONE,
        ) else this
    inline fun selected(hasProxyTarget: () -> Boolean): QuickStartState =
        if (visible && action == QuickStartAction.NODE) copy(
            step = if (hasProxyTarget()) QuickStartStep.CONNECT else QuickStartStep.NODE,
            action = QuickStartAction.NONE,
        ) else this

    /** Child dialogs aren't saveable in the shell: return to the same guide step on recreation. */
    fun restored() = copy(action = QuickStartAction.NONE)
}

internal enum class QuickStartStartup { OFFER, REMEMBER_SEEN, LEAVE_UNCHANGED }

internal object QuickStartPolicy {
    fun startupDecision(
        seen: Boolean, dataLoaded: Boolean, upgradedInstall: () -> Boolean, hasSubscriptions: Boolean,
        hasRoutes: Boolean, hasSavedTarget: Boolean, disclosureAccepted: Boolean, externalLaunch: Boolean,
    ): QuickStartStartup = when {
        seen || !dataLoaded || externalLaunch -> QuickStartStartup.LEAVE_UNCHANGED
        hasSubscriptions || hasRoutes || hasSavedTarget || disclosureAccepted || upgradedInstall() ->
            QuickStartStartup.REMEMBER_SEEN
        else -> QuickStartStartup.OFFER
    }

    fun usableNodes(subscriptions: List<Subscription>, nodes: List<ProxyNode>): List<ProxyNode> {
        if (nodes.isEmpty()) return emptyList()
        val liveIds = liveProviderIds(subscriptions)
        if (liveIds.isEmpty()) return emptyList()
        return nodes.filter { !it.hidden && it.subscriptionId in liveIds }
    }

    /** The import button only needs evidence of one usable node, never a projected catalog. */
    fun hasUsableNode(subscriptions: List<Subscription>, nodes: List<ProxyNode>): Boolean {
        if (nodes.isEmpty()) return false
        val liveIds = liveProviderIds(subscriptions)
        return liveIds.isNotEmpty() && nodes.any { !it.hidden && it.subscriptionId in liveIds }
    }

    private fun liveProviderIds(subscriptions: List<Subscription>): Set<String> = buildSet {
        for (source in subscriptions) if (source.enabled && source.hasRuntimePayload) add(source.id)
    }

    /** Direct and reject choices are valid routes, but cannot complete a proxy-node guide step. */
    fun hasProxyTarget(target: RouteTarget?, nodes: List<ProxyNode>, groups: List<CustomProxyGroup> = emptyList()): Boolean {
        if (nodes.isEmpty() || target == null) return false
        return when (target.kind) {
            RouteKind.AUTO -> target.subscriptionId != null && nodes.any { it.subscriptionId == target.subscriptionId }
            RouteKind.FIXED -> nodes.any { it.id == target.nodeId && it.subscriptionId == target.subscriptionId }
            RouteKind.GROUP -> groups.firstOrNull { it.id == target.groupId }?.let { group ->
                if (group.advanced) io.weave.client.routing.groupGraph(groups,nodes).resolve(group.id) != null
                else QuickStartGroupReadiness.hasUsableTargets(nodes, group.members, group.forwardingHops)
            } ?: false
            RouteKind.DIRECT, RouteKind.BLOCK -> false
        }
    }
}
