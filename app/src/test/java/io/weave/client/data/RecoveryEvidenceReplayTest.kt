package io.weave.client.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryEvidenceReplayTest {
    @Test fun historicalOutcomeIsNotCurrentConnectivity() {
        assertEquals(RecoveryEvidence.EMPTY,RecoveryState().localEvidence())
        assertEquals(RecoveryEvidence.PAST,RecoveryState(lastHealthyAtMillis=100).localEvidence())
        val failure=RecoveryState(failureCount=1)
        assertEquals(RecoveryEvidence.NO_UNDERLAY,failure.copy(lastFailure="S04:underlying_network_unavailable").localEvidence())
        assertEquals(RecoveryEvidence.NO_INTERFACE,failure.copy(lastFailure="S04:vpn_interface_failed").localEvidence())
        assertEquals(RecoveryEvidence.UNKNOWN,failure.copy(lastFailure="S04:vpn_interface_failed private.test").localEvidence())
        assertEquals(RecoveryEvidence.REJECTED,failure.copy(lastFailure="candidate_validation_failed:rules_invalid").localEvidence())
        assertEquals(RecoveryEvidence.RESTORED,failure.copy(lastFailure="candidate_start_failed;previous_runtime_restored").localEvidence())
        assertEquals(RecoveryEvidence.EMPTY,failure.copy(failureCount=0,lastFailure="candidate_and_rollback_failed").localEvidence())
        assertEquals(RecoveryEvidence.SAFE,failure.copy(safeMode=true).localEvidence())
    }
}
