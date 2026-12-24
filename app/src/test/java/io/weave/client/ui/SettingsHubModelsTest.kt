package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsHubModelsTest {
    @Test fun grantRemainingRoundsUpAndNeverGoesNegative() {
        assertEquals("0:00", formatGrantRemaining(-5_000L))
        assertEquals("0:00", formatGrantRemaining(0L))
        assertEquals("0:01", formatGrantRemaining(1L))
        assertEquals("1:00", formatGrantRemaining(60_000L))
        assertEquals("9:59", formatGrantRemaining(598_001L))
        assertEquals("1:00:00", formatGrantRemaining(3_600_000L))
        assertEquals("2:05:09", formatGrantRemaining(7_509_000L))
        assertEquals("1 d 0:00:01", formatGrantRemaining(86_401_000L))
        assertEquals("7 d 0:00:00", formatGrantRemaining(604_800_000L))
    }

    @Test fun shareFlowStageFollowsSwitchAddressAndGuests() {
        assertEquals(ShareFlowStage.OFF, shareFlowStage(enabled = false, active = true, addressReady = true, devices = 3))
        assertEquals(ShareFlowStage.WAITING, shareFlowStage(enabled = true, active = false, addressReady = true, devices = 0))
        assertEquals(ShareFlowStage.WAITING, shareFlowStage(enabled = true, active = true, addressReady = false, devices = 2))
        assertEquals(ShareFlowStage.READY, shareFlowStage(enabled = true, active = true, addressReady = true, devices = 0))
        assertEquals(ShareFlowStage.SERVING, shareFlowStage(enabled = true, active = true, addressReady = true, devices = 1))
    }

    @Test fun privacyCoverageCountsEachEvidenceArea() {
        assertEquals(0, privacyEvidenceCoverage(false, false, false, false, false))
        assertEquals(2, privacyEvidenceCoverage(true, false, false, false, true))
        assertEquals(PRIVACY_EVIDENCE_AREAS, privacyEvidenceCoverage(true, true, true, true, true))
    }
}
