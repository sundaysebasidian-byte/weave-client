package io.weave.client.core.vpn

/**
 * Pure state reducer for PackageInstaller handoff. Persist under ProfileStorage.access.
 * No I/O or runtime side effects here. The service alone can acknowledge its actual TUN teardown.
 * The exact install ID and original live VPN owner distinguish callbacks from old installers.
 */
internal data class UpdatePauseOwner(val pid: Int, val started: Long, val boot: Int) {
    fun validAt(currentBoot: Int) = pid > 0 && started > 0L && boot >= 0 && boot == currentBoot
}

internal enum class UpdateRoute { IDLE, APP, UNCONFIRMED }
internal enum class UpdateInstallPermit { IDLE, TUN_CLOSED }

internal enum class UpdatePausePhase { REQUESTED, STOPPING, CANCELLED_STOPPING, PAUSED, RESUME_PENDING }
internal enum class UpdatePauseEffect { NONE, STOP, ACK_PAUSED, RESUME }

internal data class UpdatePauseTicket(
    val sessionId: Int,
    val owner: UpdatePauseOwner,
    val phase: UpdatePausePhase,
    val changedAt: Long,
) {
    // Same legacy 10-minute replacement window; updated when acknowledged/cancelled.
    // STOPPING stays owned by its original live worker until it closes or is invalidated.
    fun matches(id: Int, boot: Int, now: Long) =
        id >= 0 && sessionId == id && owner.validAt(boot) && changedAt > 0L &&
            (phase == UpdatePausePhase.STOPPING || phase == UpdatePausePhase.CANCELLED_STOPPING ||
                now - changedAt in 0L..600_000L)
}

internal data class UpdatePauseChange(
    val ticket: UpdatePauseTicket?,
    val effect: UpdatePauseEffect = UpdatePauseEffect.NONE,
)

internal object UpdatePauseProtocol {
    fun reserve(old: UpdatePauseTicket?, id: Int, owner: UpdatePauseOwner, boot: Int, now: Long): UpdatePauseTicket? =
        when {
            old != null -> old // Never overwrite another live installer.
            id < 0 || now <= 0 || !owner.validAt(boot) -> null
            else -> UpdatePauseTicket(id, owner, UpdatePausePhase.REQUESTED, now)
        }

    fun claim(old: UpdatePauseTicket?, id: Int, owner: UpdatePauseOwner, boot: Int, now: Long): UpdatePauseChange {
        if (old == null || !old.matches(id, boot, now) || old.owner != owner ||
            old.phase != UpdatePausePhase.REQUESTED) return UpdatePauseChange(old)
        return UpdatePauseChange(old.copy(phase = UpdatePausePhase.STOPPING, changedAt = now), UpdatePauseEffect.STOP)
    }

    fun cancel(old: UpdatePauseTicket?, id: Int, boot: Int, now: Long): UpdatePauseChange {
        if (old == null || !old.matches(id, boot, now)) return UpdatePauseChange(old)
        return when (old.phase) {
            // The stop command has not acquired ownership: a delayed stop must now be ignored.
            UpdatePausePhase.REQUESTED -> UpdatePauseChange(null)
            UpdatePausePhase.STOPPING -> UpdatePauseChange(old.copy(phase = UpdatePausePhase.CANCELLED_STOPPING, changedAt = now))
            UpdatePausePhase.CANCELLED_STOPPING -> UpdatePauseChange(old)
            // The actual tunnel is closed; now, and only now, a bound recovery may be sent.
            UpdatePausePhase.PAUSED -> UpdatePauseChange(old.copy(phase = UpdatePausePhase.RESUME_PENDING, changedAt = now),
                UpdatePauseEffect.RESUME)
            // A duplicate callback must not dispatch another start.
            UpdatePausePhase.RESUME_PENDING -> UpdatePauseChange(old)
        }
    }

    fun closed(old: UpdatePauseTicket?, id: Int, owner: UpdatePauseOwner, boot: Int, now: Long): UpdatePauseChange {
        if (old == null || !old.matches(id, boot, now) || old.owner != owner) return UpdatePauseChange(old)
        return when (old.phase) {
            UpdatePausePhase.STOPPING -> UpdatePauseChange(old.copy(phase = UpdatePausePhase.PAUSED, changedAt = now),
                UpdatePauseEffect.ACK_PAUSED)
            UpdatePausePhase.CANCELLED_STOPPING -> UpdatePauseChange(old.copy(phase = UpdatePausePhase.RESUME_PENDING, changedAt = now),
                UpdatePauseEffect.RESUME)
            else -> UpdatePauseChange(old)
        }
    }

    fun canRecover(old: UpdatePauseTicket?, id: Int, boot: Int, now: Long): Boolean =
        old != null && old.matches(id, boot, now) && old.phase == UpdatePausePhase.RESUME_PENDING
}
