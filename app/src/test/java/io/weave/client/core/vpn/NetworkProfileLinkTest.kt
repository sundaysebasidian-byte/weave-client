package io.weave.client.core.vpn

import io.weave.client.routing.LinkClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NetworkProfileLinkTest {
    @Test fun onlyWifiMeteringChangesThePhysicalProfileClass() {
        for (cellular in listOf(false, true)) for (wifi in listOf(false, true)) {
            val unmetered = profileLink(cellular, wifi, unmetered = true)
            val metered = profileLink(cellular, wifi, unmetered = false)
            when {
                cellular -> {
                    assertEquals(LinkClass.CELLULAR, unmetered)
                    assertEquals(unmetered, metered)
                }
                wifi -> {
                    assertEquals(LinkClass.WIFI, unmetered)
                    assertEquals(LinkClass.METERED, metered)
                    assertNotEquals(unmetered, metered)
                }
                else -> assertEquals(LinkClass.OTHER, metered.also { assertEquals(it, unmetered) })
            }
        }
    }
}
