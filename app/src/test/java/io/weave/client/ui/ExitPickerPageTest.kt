package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitPickerPageTest {
    private fun node(id: String, name: String) = ProxyNode(id, name, "", "s", "ss", null)

    @Test fun regionsFollowTheProvidersOrderWithFavouritesFirstAndUnknownLast() {
        val rows = listOf(
            node("x", "Relay"), node("jp1", "🇯🇵 Tokyo 1"), node("hk", "🇭🇰 Central"),
            node("jp2", "🇯🇵 Tokyo 2"), node("us", "🇺🇸 Seattle"),
        )
        val regions = nodeRegions(rows, setOf("s/us", "other/hk"))
        assertEquals(
            listOf(listOf("us"), listOf("jp1", "jp2"), listOf("hk"), listOf("x")),
            regions.map { region -> region.nodes.map { it.id } },
        )
        assertEquals(listOf(null, "JP", "HK", null), regions.map { it.code })
        assertEquals(listOf(true, false, false, false), regions.map { it.favorite })
        assertTrue(nodeRegions(emptyList(), emptySet()).isEmpty())
    }

    @Test fun aLongerDelayAlwaysDrawsALongerLineWithinItsBounds() {
        val reach = listOf(20, 40, 120, 300, 700, 800).map(::delayReach)
        assertEquals(reach.sorted(), reach)
        assertEquals(reach.size, reach.toSet().size)
        assertEquals(1f, delayReach(9_000))
        assertTrue(delayReach(0) > 0f)
    }

    @Test fun theLinkStaysDashedUntilSomethingWasMeasured() {
        assertEquals(LinkLook(), LinkLook.of(verified = false, checking = false, failed = false, latencyMs = null))
        assertTrue(LinkLook.of(verified = false, checking = true, failed = false, latencyMs = 90).checking)
        val quick = LinkLook.of(verified = false, checking = false, failed = false, latencyMs = 90)
        assertTrue(quick.measured)
        assertEquals(0f, quick.roughness)
        assertFalse(quick.broken)
        assertTrue(LinkLook.of(verified = true, checking = false, failed = false, latencyMs = 500).roughness in 0.4f..0.6f)
        assertTrue(LinkLook.of(verified = true, checking = false, failed = false, latencyMs = 2_000).broken)
        assertTrue(LinkLook.of(verified = false, checking = false, failed = true, latencyMs = null).broken)
    }
}
