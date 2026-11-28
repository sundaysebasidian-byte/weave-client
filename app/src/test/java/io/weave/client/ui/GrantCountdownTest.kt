package io.weave.client.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class GrantCountdownTest {
    @Test fun noGrantsScheduleNoTimer() = runBlocking {
        tickGrantCountdown(null, { error("no clock") }, { error("no update") }, { error("no timer") })
    }

    @Test fun publishesExpiryThenStopsIncludingForAlreadyExpiredGrants() = runBlocking {
        var clock = 50L
        val values = mutableListOf<Long>()
        val delays = mutableListOf<Long>()
        tickGrantCountdown(2_120, { clock }, { values.add(it) }) { delays.add(it); clock += it }
        assertEquals(listOf(1_000L, 1_000L, 70L), delays)
        assertEquals(listOf(50L, 1_050L, 2_050L, 2_120L), values)
        tickGrantCountdown(2_000, { clock }, { values.add(it) }) { error("already expired") }
        assertEquals(2_120L, values.last())
    }
}
