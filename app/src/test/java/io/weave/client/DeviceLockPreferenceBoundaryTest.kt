package io.weave.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class DeviceLockPreferenceBoundaryTest {
    @Test fun missingAndEverySupportedTimeoutPreserveTheirMeaning() {
        for (value in listOf(-1, 0, 1, 5, 15)) assertEquals(value, readDeviceLockMinutes { value })
    }

    @Test fun corruptTimeoutCannotDisableOrProlongAuthentication() {
        for (value in listOf(Int.MIN_VALUE, -100, -2, 2, 4, 6, 14, 16, Int.MAX_VALUE)) {
            assertEquals("stored timeout $value", 0, readDeviceLockMinutes { value })
        }
    }

    @Test fun wrongPreferenceTypeIsRecoverableWithoutSilentlyDisablingLock() {
        assertEquals(0, readDeviceLockMinutes { throw ClassCastException("wrong stored type") })
    }

    @Test fun unrelatedProgrammingFailureIsNotSwallowed() {
        val failure = IllegalStateException("unexpected")
        try {
            readDeviceLockMinutes { throw failure }
            fail("actual unrelated error was swallowed")
        } catch (actual: IllegalStateException) {
            assertSame(failure, actual)
        }
    }
}
