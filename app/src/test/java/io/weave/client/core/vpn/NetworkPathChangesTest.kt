package io.weave.client.core.vpn

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NetworkPathChangesTest {
    @Test fun `initial and duplicate callbacks never rebuild healthy tunnel`() {
        val paths = NetworkPathChanges<String, String>()
        repeat(100) { assertFalse(paths.changed("wifi", "dns1,mtu1500")) }
        assertTrue(paths.changed("wifi", "dns2,mtu1400"))
        assertFalse(paths.changed("wifi", "dns2,mtu1400"))
        assertFalse(paths.changed("mobile", "dns2,mtu1400"))
    }
    @Test fun `lost and stopped networks do not retain stale baselines`() {
        val paths = NetworkPathChanges<Int, Int>()
        paths.changed(1, 1); paths.remove(1)
        assertFalse(paths.changed(1, 2))
        paths.clear()
        assertFalse(paths.changed(1, 3))
    }

    @Test fun returningDualStackLinkWakesOnlyItsOwnCheckOnce() = runBlocking {
        for (ipv4First in listOf(true, false)) {
            val link = DualStackHandover<Int>()
            link.observe(1, "wifi", true, true)
            link.observe(2, "wifi", ipv4First, !ipv4First)
            assertFalse(link.awaitSecondRoute(1) { true })
            val check = async(start = CoroutineStart.UNDISPATCHED) { link.awaitSecondRoute(2) { true } }
            assertFalse(link.observe(2, "wifi", ipv4First, !ipv4First))
            assertTrue(link.observe(2, "wifi", true, true))
            assertFalse(link.observe(2, "wifi", true, true))
            assertTrue(check.await())
            assertFalse(link.awaitSecondRoute(2) { true })
        }
    }

    @Test fun singleStackAndUnrelatedLinksNeverWait() = runBlocking {
        val link = DualStackHandover<Int>()
        link.observe(1, "wifi", true, false)
        link.observe(2, "wifi", true, false)
        assertFalse(link.awaitSecondRoute(2) { true })
        link.observe(2, "wifi", true, true)
        link.observe(3, "cell", true, false)
        assertFalse(link.awaitSecondRoute(3) { true })
        link.observe(3, "cell", true, true)
        link.observe(3, "cell", true, false)
        assertFalse(link.awaitSecondRoute(3) { true })
        link.observe(3, "cell", true, true)
        link.clear()
        link.observe(4, "cell", true, false)
        assertFalse(link.awaitSecondRoute(4) { true })
    }

    @Test fun timeoutIsBoundedAndLateChangesAreHandledNormally() = runBlocking {
        val link = DualStackHandover<Int>(graceMillis = 1)
        link.observe(1, "wifi", true, true)
        link.observe(2, "wifi", true, false)
        assertTrue(link.awaitSecondRoute(2) { true })
        assertFalse(link.awaitSecondRoute(2) { true })
        assertFalse(link.observe(2, "wifi", true, true))
    }

    @Test fun staleOrCancelledCheckCannotConsumeANewRoute() = runBlocking {
        val link = DualStackHandover<Int>()
        link.observe(1, "wifi", true, true)
        link.observe(2, "wifi", true, false)
        var current = true
        val stale = async(start = CoroutineStart.UNDISPATCHED) { link.awaitSecondRoute(2) { current } }
        current = false
        assertFalse(link.observe(2, "wifi", true, true))
        stale.cancelAndJoin()
        link.observe(3, "wifi", true, false)
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { link.awaitSecondRoute(3) { true } }
        cancelled.cancel()
        assertFalse(link.observe(3, "wifi", true, true))
        cancelled.join()
    }
}
