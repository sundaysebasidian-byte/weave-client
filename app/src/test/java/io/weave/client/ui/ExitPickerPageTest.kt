package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import org.junit.Assert.assertEquals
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

    @Test fun smallNeighbouringPlacesShareOneList() {
        fun region(code: String?, count: Int, favorite: Boolean = false) =
            NodeRegion(code, favorite, List(count) { node("$code$it", code.orEmpty()) })
        val joined = joinSmallRegions(listOf(
            region("ST", 1, favorite = true), region("HK", 2), region("JP", 1), region("US", 3), region("SG", 1),
        ))
        assertEquals(listOf(1, 3, 3, 1), joined.map { it.nodes.size })
        assertEquals(listOf(false, true, false, false), joined.map { it.mixed })
        assertEquals("a single small place keeps its name", "SG", joined.last().code)
    }
}
