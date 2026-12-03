package io.weave.client.core.vpn

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class HotspotBindingTest {
    @Test fun noHotspotOrAmbiguousHotspotsCannotBecomeBindings() {
        listOf(emptySet(), setOf("guest1","guest2"), setOf("")).forEach {
            assertNull(hotspotBinding(it) { error("Other interfaces must not be enumerated") })
        }
    }
    @Test fun onlyAdvertisesPrivateAddressesOnTheExactTetherInterface() {
        val binding = hotspotBinding(setOf("fixture-ap")) {
            assertEquals("fixture-ap", it)
            listOf("fd00::2", "192.168.55.1", "127.0.0.1", "0.0.0.0", "203.0.113.2", "fe80::a",
                "192.168.55.1", "::1", "2001:db8::a").map(InetAddress::getByName)
        }!!
        assertEquals("fixture-ap", binding.interfaceName)
        assertEquals(listOf("192.168.55.1", InetAddress.getByName("fd00::2").hostAddress), binding.addresses)
        assertNull(hotspotBinding(setOf("fixture-ap")) { emptyList() })
    }
}
