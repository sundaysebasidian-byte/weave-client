package io.weave.client.ui

import io.weave.client.core.diagnostics.SharedDevice
import io.weave.client.core.diagnostics.SharedDeviceKey
import io.weave.client.core.hotspot.HotspotDevice
import io.weave.client.data.LanShareGrant
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareDevicesTest {
    private fun grant(id: Char, expires: Long = 1_000) =
        LanShareGrant("weavepeer-${id.toString().repeat(32)}-$expires-1024", "fixture", null, expires, 1024, label = "Guest $id")

    private fun live(address: String, user: String?) =
        SharedDevice(SharedDeviceKey(address, user), listOf("1"), 1, 2, emptyList(), true, true)

    @Test fun everyRouteEndsUpInOneListWithDevicesInUseFirst() {
        val idle = grant('a')
        val used = grant('b')
        val rows = shareDevices(
            listOf(idle, used, grant('c', expires = 400)),
            listOf(live("192.168.1.8", used.user), live("192.168.1.9", used.user), live("192.168.1.7", null), live("192.168.1.6", "revoked")),
            listOf(HotspotDevice("02:00:00:00:00:01", null, null)), listOf("02:00:00:00:00:02"), now = 500,
        )
        assertEquals(
            listOf("grant.${used.user}", "known.192.168.1.7/", "hotspot.02:00:00:00:00:01", "grant.${idle.user}", "blocked.02:00:00:00:00:02"),
            rows.map { it.key },
        )
        assertEquals(2, (rows.first() as ShareDevice.Guest).live.size)
        assertEquals(3, rows.count { it.inUse })
    }

    @Test fun remainingTimeUsesWholeUnits() {
        assertEquals("1 min", coarseRemaining(1))
        assertEquals("59 min", coarseRemaining(59 * 60_000L))
        assertEquals("24 h", coarseRemaining(24 * 3_600_000L))
        assertEquals("6 d", coarseRemaining(7 * 86_400_000L - 60_000))
        assertEquals("0 min", coarseRemaining(-5))
    }

    @Test fun newGrantsLastADayAtFullSpeed() {
        assertEquals(GrantDraftLimits(86_400_000L, 20 * 1024 * 1024), grantDraftLimits("$DEFAULT_GRANT_MINUTES", "$MAX_GRANT_KIB"))
        assertEquals("20 MiB/s", grantRate(MAX_GRANT_KIB))
        assertEquals("256 KiB/s", grantRate(256))
    }
}
