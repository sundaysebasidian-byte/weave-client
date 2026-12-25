package io.weave.client.ui

import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StartupCheck

/*
 * Presentation model for the Home connection hero.
 *
 * The hero is a fixed frame: a status mark, one headline, one supporting line and one primary
 * action. Everything that varies between states is chosen here, as plain data, so the layout can
 * measure every candidate string up front (see StableTextSlot) and keep an identical outer
 * geometry whichever state is active. Longer guidance or recovery actions never enter the frame;
 * they belong to [HeroIssue], which is shown as its own surface below the hero.
 */

/** Stable label written by RouteReferenceSanitizer when a saved exit no longer exists. */
internal const val INVALID_EXIT_LABEL = "出口已失效，请重新选择"

internal enum class ExitReadiness {
    /** A valid default exit is selected. */
    READY,
    /** No exit chosen; the runtime falls back to the first usable subscription. */
    MISSING,
    /** The saved exit was deleted; strict validation requires a new choice. */
    INVALID,
    /** Direct mode ignores the default exit entirely. */
    NOT_USED,
}

internal fun exitReadiness(state: DashboardState): ExitReadiness {
    val target = state.defaultRouteTarget
    return when {
        state.routingMode == RoutingMode.DIRECT -> ExitReadiness.NOT_USED
        target == null -> ExitReadiness.MISSING
        target.label == INVALID_EXIT_LABEL -> ExitReadiness.INVALID
        else -> ExitReadiness.READY
    }
}

/**
 * Only an exit verified by the app's own check is shown as positive. An established tunnel is
 * progress, not proof that the exit works or that the network is private.
 */
internal fun pathTone(status: NetworkPathStatus): WeaveStatusTone = when (status) {
    NetworkPathStatus.VERIFIED -> WeaveStatusTone.POSITIVE
    NetworkPathStatus.TUN_READY, NetworkPathStatus.STARTING -> WeaveStatusTone.PROGRESS
    NetworkPathStatus.WAITING_NETWORK, NetworkPathStatus.RECOVERING -> WeaveStatusTone.CAUTION
    NetworkPathStatus.INACTIVE -> WeaveStatusTone.NEUTRAL
}

/** The headlines the hero can show: one per connection state, and one for a node that is down. */
internal enum class HeroHeadline(val source: String) {
    DISCONNECTED("未连接"),
    CONNECTING("正在连接"),
    CONNECTED("已连接"),
    /** The tunnel is up but its node does not answer; the VPN stays connected. */
    UNREACHABLE("节点不通"),
    OFFLINE("本地没网"),
    FAILED("连接未建立"),
}

/**
 * The supporting line. Each entry is one short phrase that fits a single line at the hero's
 * narrowest supported width; anything longer is an issue surface, not hero copy.
 */
internal enum class HeroDetail(val source: String, val tone: WeaveStatusTone) {
    LOADING("正在读取", WeaveStatusTone.NEUTRAL),
    SUBSCRIPTIONS_FAILED("无法读取节点", WeaveStatusTone.CRITICAL),
    READY("准备就绪", WeaveStatusTone.NEUTRAL),
    EXIT_INVALID("出口已失效", WeaveStatusTone.CAUTION),
    EMPTY_LIBRARY("还没有订阅", WeaveStatusTone.NEUTRAL),
    CORE_UNAVAILABLE("内核不可用", WeaveStatusTone.CRITICAL),
    ESTABLISHING("正在建立隧道", WeaveStatusTone.NEUTRAL),
    EXIT_VERIFIED("出口已验证", WeaveStatusTone.NEUTRAL),
    /**
     * The tunnel is up but the app holds no reachability evidence yet. A plain statement of fact:
     * it does not claim the network works, does not claim it failed and does not promise that a
     * check is running. Only the user-started network check turns this into [EXIT_VERIFIED].
     */
    REACHABILITY_UNCHECKED("连通性未检测", WeaveStatusTone.NEUTRAL),
    WAITING_NETWORK("等待网络", WeaveStatusTone.CAUTION),
    RECOVERING("正在恢复", WeaveStatusTone.CAUTION),
    CHECK_EXIT("请检查出口或网络", WeaveStatusTone.CRITICAL),
}

/**
 * The status mark. [CHECK] is a proof symbol and is reserved for an exit the app has verified;
 * a tunnel that is merely up, waiting or recovering shows [LINK], which says "linked" and nothing
 * about whether traffic gets through.
 */
internal enum class HeroGlyph { POWER, PROGRESS, LINK, CHECK, WARNING }

internal enum class HeroAction { CONNECT, DISCONNECT, IN_PROGRESS, RETRY, CHOOSE_EXIT, IMPORT }

internal data class HeroModel(
    val headline: HeroHeadline,
    val detail: HeroDetail,
    val tone: WeaveStatusTone,
    val glyph: HeroGlyph,
    val action: HeroAction,
    val actionLabel: String,
    val actionEnabled: Boolean,
    val actionEmphasized: Boolean,
)

internal fun heroModel(state: DashboardState): HeroModel {
    val readiness = exitReadiness(state)
    val coreMissing = !state.coreAvailable
    val idle = state.connectionState == ConnectionState.DISCONNECTED || state.connectionState == ConnectionState.ERROR
    val failed = state.connectionState == ConnectionState.ERROR
    if (idle && state.startupCheck != StartupCheck.COMPLETE) {
        val loading = state.startupCheck == StartupCheck.PENDING
        return HeroModel(
            headline = if (failed) HeroHeadline.FAILED else HeroHeadline.DISCONNECTED,
            detail = if (loading) HeroDetail.LOADING else HeroDetail.SUBSCRIPTIONS_FAILED,
            tone = if (loading) WeaveStatusTone.NEUTRAL else WeaveStatusTone.CRITICAL,
            glyph = if (loading) HeroGlyph.POWER else HeroGlyph.WARNING,
            action = HeroAction.CONNECT,
            actionLabel = "连接",
            actionEnabled = false,
            actionEmphasized = true,
        )
    }
    if (idle && !coreMissing) {
        val invalid = readiness == ExitReadiness.INVALID
        if (invalid || (readiness == ExitReadiness.MISSING && state.hasUsableSubscription == false)) {
            return HeroModel(
                headline = if (failed) HeroHeadline.FAILED else HeroHeadline.DISCONNECTED,
                detail = if (invalid) HeroDetail.EXIT_INVALID else HeroDetail.EMPTY_LIBRARY,
                tone = if (invalid) WeaveStatusTone.CAUTION else WeaveStatusTone.NEUTRAL,
                glyph = if (invalid) HeroGlyph.WARNING else HeroGlyph.POWER,
                action = if (invalid) HeroAction.CHOOSE_EXIT else HeroAction.IMPORT,
                actionLabel = if (invalid) "选择出口" else "添加订阅",
                actionEnabled = true,
                actionEmphasized = true,
            )
        }
    }
    return when (state.connectionState) {
        ConnectionState.CONNECTED -> HeroModel(
            headline = HeroHeadline.CONNECTED,
            detail = connectedDetail(state.networkPathStatus),
            tone = pathTone(state.networkPathStatus),
            glyph = if (state.networkPathStatus == NetworkPathStatus.VERIFIED) HeroGlyph.CHECK else HeroGlyph.LINK,
            action = HeroAction.DISCONNECT,
            actionLabel = "断开",
            actionEnabled = true,
            actionEmphasized = false,
        )
        ConnectionState.CONNECTING -> {
            val status = state.networkPathStatus
            val recovering = status == NetworkPathStatus.WAITING_NETWORK || status == NetworkPathStatus.RECOVERING
            HeroModel(
                headline = HeroHeadline.CONNECTING,
                detail = if (recovering) connectedDetail(status) else HeroDetail.ESTABLISHING,
                tone = if (recovering) pathTone(status) else WeaveStatusTone.PROGRESS,
                glyph = HeroGlyph.PROGRESS,
                action = if (recovering) HeroAction.DISCONNECT else HeroAction.IN_PROGRESS,
                actionLabel = if (recovering) "断开" else "正在连接",
                actionEnabled = recovering,
                actionEmphasized = !recovering,
            )
        }
        ConnectionState.ERROR -> HeroModel(
            headline = HeroHeadline.FAILED,
            detail = if (coreMissing) HeroDetail.CORE_UNAVAILABLE else HeroDetail.CHECK_EXIT,
            tone = WeaveStatusTone.CRITICAL,
            glyph = HeroGlyph.WARNING,
            action = HeroAction.RETRY,
            actionLabel = "重试连接",
            actionEnabled = !coreMissing,
            actionEmphasized = true,
        )
        ConnectionState.DISCONNECTED -> HeroModel(
            headline = HeroHeadline.DISCONNECTED,
            detail = if (coreMissing) HeroDetail.CORE_UNAVAILABLE else HeroDetail.READY,
            tone = if (coreMissing) WeaveStatusTone.CRITICAL else WeaveStatusTone.NEUTRAL,
            glyph = HeroGlyph.POWER,
            action = HeroAction.CONNECT,
            actionLabel = "连接",
            actionEnabled = !coreMissing,
            actionEmphasized = true,
        )
    }
}

private fun connectedDetail(status: NetworkPathStatus): HeroDetail = when (status) {
    NetworkPathStatus.VERIFIED -> HeroDetail.EXIT_VERIFIED
    NetworkPathStatus.TUN_READY -> HeroDetail.REACHABILITY_UNCHECKED
    NetworkPathStatus.WAITING_NETWORK -> HeroDetail.WAITING_NETWORK
    NetworkPathStatus.RECOVERING -> HeroDetail.RECOVERING
    NetworkPathStatus.STARTING, NetworkPathStatus.INACTIVE -> HeroDetail.ESTABLISHING
}

internal enum class HeroIssueKind { SUBSCRIPTIONS_FAILED, CORE_UNAVAILABLE, CONNECTION_FAILED, CONFIGURATION_RETAINED }

/**
 * Essential guidance that is too long, or too actionable, for the fixed hero frame. It is shown
 * as a separate bounded surface directly under the hero so the hero itself never changes size.
 */
internal data class HeroIssue(
    val kind: HeroIssueKind,
    val message: String,
    /** Offer "change exit" next to the message; pointless when direct mode ignores the exit. */
    val offersExitChange: Boolean,
)

internal fun heroIssue(state: DashboardState): HeroIssue? = when {
    state.connectionState == ConnectionState.CONNECTED && state.retainedConfiguration != null -> HeroIssue(
        kind = HeroIssueKind.CONFIGURATION_RETAINED,
        message = state.retainedConfiguration.reason,
        offersExitChange = false,
    )
    state.connectionState == ConnectionState.CONNECTED ||
        state.connectionState == ConnectionState.CONNECTING -> null
    state.startupCheck == StartupCheck.PENDING -> null
    state.startupCheck == StartupCheck.SUBSCRIPTIONS_FAILED -> HeroIssue(
        kind = HeroIssueKind.SUBSCRIPTIONS_FAILED,
        message = "订阅读取失败，请重新打开应用",
        offersExitChange = false,
    )
    !state.coreAvailable -> HeroIssue(
        kind = HeroIssueKind.CORE_UNAVAILABLE,
        message = "原生内核加载失败，已禁止建立 VPN",
        offersExitChange = false,
    )
    state.connectionState == ConnectionState.ERROR -> {
        val readiness = exitReadiness(state)
        val fallback = when (readiness) {
            ExitReadiness.INVALID -> INVALID_EXIT_LABEL
            ExitReadiness.NOT_USED -> "重试连接"
            ExitReadiness.MISSING -> if (state.hasUsableSubscription == false) "还没有订阅"
            else "连接未能建立。可直接重试，或更换出口后再连接。"
            ExitReadiness.READY -> "连接未能建立。可直接重试，或更换出口后再连接。"
        }
        HeroIssue(
            kind = HeroIssueKind.CONNECTION_FAILED,
            message = state.connectionFailure?.takeIf { it.isNotBlank() } ?: fallback,
            offersExitChange = readiness != ExitReadiness.NOT_USED &&
                !(readiness == ExitReadiness.MISSING && state.hasUsableSubscription == false),
        )
    }
    else -> null
}
