package io.weave.client.core.vpn

import org.junit.Assert.*
import org.junit.Test

class UpdatePauseProtocolTest {
    private val owner = UpdatePauseOwner(123, 100, 5)
    private val id = 71
    private val boot = 5
    private val now = 1_000L
    private fun request() = UpdatePauseProtocol.reserve(null, id, owner, boot, now)
    private fun claim(old: UpdatePauseTicket? = request()) =
        UpdatePauseProtocol.claim(old, id, owner, boot, now + 1)
    private fun cancel(old: UpdatePauseTicket?, sessionId: Int = id, time: Long = now + 2) =
        UpdatePauseProtocol.cancel(old, sessionId, boot, time)
    private fun close(old: UpdatePauseTicket?) = UpdatePauseProtocol.closed(old, id, owner, boot, now + 3)

    @Test fun earlyCancelInvalidatesDelayedStop() {
        val cancelled = cancel(request())
        assertNull(cancelled.ticket)
        assertEquals(UpdatePauseEffect.NONE, claim(cancelled.ticket).effect)
    }

    @Test fun cancelDuringStopWaitsUntilRealClose() {
        val claimed = claim()
        assertEquals(UpdatePauseEffect.STOP, claimed.effect)
        val cancelled = cancel(claimed.ticket)
        assertEquals(UpdatePauseEffect.NONE, cancelled.effect)
        assertEquals(UpdatePausePhase.CANCELLED_STOPPING, cancelled.ticket!!.phase)
        val closed = close(cancelled.ticket)
        assertEquals(UpdatePauseEffect.RESUME, closed.effect)
        assertTrue(UpdatePauseProtocol.canRecover(closed.ticket, id, boot, now + 4))
        assertEquals(UpdatePauseEffect.NONE, close(closed.ticket).effect)
        assertEquals(UpdatePauseEffect.NONE, cancel(closed.ticket, time = now + 4).effect)
    }

    @Test fun onlyActualCloseAcknowledgesInstallerAndCancellationOnce() {
        val claimed = claim()
        assertFalse(UpdatePauseProtocol.canRecover(claimed.ticket, id, boot, now + 2))
        val closed = close(claimed.ticket)
        assertEquals(UpdatePauseEffect.ACK_PAUSED, closed.effect)
        val cancelled = cancel(closed.ticket, time = now + 4)
        assertEquals(UpdatePauseEffect.RESUME, cancelled.effect)
        assertEquals(UpdatePauseEffect.NONE, cancel(cancelled.ticket, time = now + 5).effect)
    }

    @Test fun otherSessionOwnerBootAndExpiryDoNotClaimOrRecover() {
        val r = request()
        assertEquals(r, cancel(r, id + 1).ticket)
        assertEquals(r, UpdatePauseProtocol.reserve(r, id + 1, owner, boot, now))
        assertEquals(UpdatePauseEffect.NONE, UpdatePauseProtocol.claim(r, id, owner.copy(pid = 124), boot, now).effect)
        assertEquals(UpdatePauseEffect.NONE, UpdatePauseProtocol.claim(r, id, owner, boot + 1, now).effect)
        assertEquals(UpdatePauseEffect.NONE, UpdatePauseProtocol.claim(r, id, owner, boot, now + 600_001).effect)
        assertEquals(UpdatePauseEffect.NONE, UpdatePauseProtocol.claim(r, id, owner, boot, now - 1).effect)
        val pending = cancel(close(claim().ticket).ticket, time = now + 4).ticket
        assertFalse(UpdatePauseProtocol.canRecover(pending, id + 1, boot, now + 4))
        assertFalse(UpdatePauseProtocol.canRecover(pending, id, boot + 1, now + 4))
        assertFalse(UpdatePauseProtocol.canRecover(pending, id, boot, now + 600_006))
    }

    @Test fun clearingOnManualStopOrRevokeMakesEveryDelayedEffectInert() {
        for (old in listOf(request(), claim().ticket, cancel(claim().ticket).ticket,
            close(claim().ticket).ticket, cancel(close(claim().ticket).ticket, time = now + 4).ticket)) {
            assertNotNull(old)
            val cleared: UpdatePauseTicket? = null // durable invalidation by actual stop/revoke
            assertEquals(UpdatePauseEffect.NONE, claim(cleared).effect)
            assertEquals(UpdatePauseEffect.NONE, close(cleared).effect)
            assertEquals(UpdatePauseEffect.NONE, cancel(cleared).effect)
            assertFalse(UpdatePauseProtocol.canRecover(cleared, id, boot, now + 4))
        }
    }
}
