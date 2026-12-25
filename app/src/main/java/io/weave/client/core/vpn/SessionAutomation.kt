package io.weave.client.core.vpn

import io.weave.client.routing.RuleClock

internal fun restoredDeadline(deadline: Long, boot: Int, now: RuleClock): Long =
    if (boot >= 0 && boot == now.boot && deadline in 1..(now.elapsed + 86_400_000L)) deadline else 0L

internal fun ownsPause(paused: Boolean, stopped: Boolean, owner: Long, current: Long): Boolean =
    paused && !stopped && owner == current
