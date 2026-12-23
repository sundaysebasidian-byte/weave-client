package io.weave.client.core.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnStopStateTest {
    private val state = VpnStopState()

    @Test
    fun `a start after a completed stop opens the lingering service again`() {
        state.request()
        state.finish(restarting = false)
        assertTrue(state.requested)
        assertTrue(state.reopen())
        assertFalse(state.requested)
    }

    @Test
    fun `a start during the shutdown stays queued`() {
        state.request()
        assertFalse(state.reopen())
        assertTrue(state.requested)
        assertFalse(state.idle)
        state.finish(restarting = true)
        assertFalse(state.requested)
        assertFalse(state.reopen())
    }

    @Test
    fun `another stop or a revocation closes it again`() {
        state.request()
        state.finish(restarting = false)
        state.request()
        assertFalse(state.reopen())
    }

    @Test
    fun `a late command may end the service only when nothing runs`() {
        assertTrue(state.idle)
        state.request()
        assertFalse(state.idle)
        state.finish(restarting = false)
        assertTrue(state.idle)
    }
}
