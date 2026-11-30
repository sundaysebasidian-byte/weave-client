package io.weave.client.data

/** Classifies the last stored event, not current VPN reachability. Unknown stays unknown. */
internal enum class RecoveryEvidence { SAFE_BOTH, SAFE, RESTORED, REJECTED, NO_UNDERLAY, NO_INTERFACE, UNKNOWN, PAST, EMPTY }

internal fun RecoveryState.localEvidence(): RecoveryEvidence = when {
    safeMode && lastFailure == "candidate_and_rollback_failed" -> RecoveryEvidence.SAFE_BOTH
    safeMode -> RecoveryEvidence.SAFE
    failureCount <= 0 -> if (lastHealthyAtMillis == null) RecoveryEvidence.EMPTY else RecoveryEvidence.PAST
    lastFailure == "candidate_start_failed;previous_runtime_restored" -> RecoveryEvidence.RESTORED
    lastFailure?.startsWith("candidate_validation_failed:") == true -> RecoveryEvidence.REJECTED
    lastFailure == "S04:underlying_network_unavailable" -> RecoveryEvidence.NO_UNDERLAY
    lastFailure == "S04:vpn_interface_failed" -> RecoveryEvidence.NO_INTERFACE
    else -> RecoveryEvidence.UNKNOWN
}
