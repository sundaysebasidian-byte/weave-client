package io.weave.client.core.vpn

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class HotspotBindingTest {
    @Test fun staleShareConfigCannotBeRetainedOnFailedReloadOrRestoredOnRollback() {
        val before = setOf("fixture-1", "fixture-2")
        assertFalse(shareGrantSnapshotAuthorized(before) { setOf("fixture-2", "fixture-3") })
        assertFalse(shareGrantSnapshotAuthorized(before) { emptySet() })
        assertFalse(shareGrantSnapshotAuthorized(before) { throw java.io.IOException("fixture") })
        assertTrue(shareGrantSnapshotAuthorized(before) { before + "fixture-3" })
        assertTrue(shareGrantSnapshotAuthorized(emptySet()) { error("no listener requires a store read") })
    }

    @Test fun noHotspotOrAmbiguousHotspotsCannotBecomeBindings() {
        listOf(emptySet(), setOf("guest1","guest2"), setOf("")).forEach {
            assertNull(hotspotBinding(it) { error("Other interfaces must not be enumerated") })
        }
    }
    @Test fun distinguishesOffPendingGatewayUnobservableAndReady() {
        assertEquals(HotspotState.OFF, observeHotspotBinding(emptySet()) { error("unexpected lookup") }.state)
        assertEquals(HotspotState.UNAVAILABLE, observeHotspotBinding(setOf("ap1","ap2")) { error("no guessing") }.state)
        val names = setOf("fixture-ap")
        assertEquals(HotspotState.UNAVAILABLE, observeHotspotBinding(names) { throw SecurityException() }.state)
        assertEquals(HotspotState.UNAVAILABLE, observeHotspotBinding(names) { throw java.net.SocketException() }.state)
        assertEquals(HotspotState.WAITING_FOR_ADDRESS, observeHotspotBinding(names) { mapOf("fixture-ap" to emptyList()) }.state)
        assertEquals(HotspotState.UNAVAILABLE, observeHotspotBinding(names) { emptyMap() }.state)
        val ip = InetAddress.getByName("192.168.78.1")
        val collision = observeHotspotBinding(names) { mapOf("fixture-ap" to listOf(ip), "fixture-uplink" to listOf(ip)) }
        assertEquals(HotspotState.UNAVAILABLE, collision.state)
        assertNull(collision.binding)
        val ready = observeHotspotBinding(names) { mapOf("fixture-ap" to listOf(ip),
            "fixture-uplink" to listOf(InetAddress.getByName("192.168.78.2"))) }
        assertEquals(HotspotState.READY, ready.state)
        assertEquals("192.168.78.1", ready.binding!!.addresses.single())
    }
    @Test fun addressEnumerationOrderCannotCauseAFalseHotspotChange() {
        val source = (1..10).map { InetAddress.getByName("192.168.55.$it") } + InetAddress.getByName("fd00::2")
        val interfaces = setOf("fixture-ap")
        val canonical = hotspotBinding(interfaces) { source }
        for (offset in source.indices) {
            val rotated = source.drop(offset) + source.take(offset)
            assertEquals(canonical, hotspotBinding(interfaces) { rotated })
            assertEquals(canonical, hotspotBinding(interfaces) { rotated.reversed() })
        }
        assertEquals(8, canonical!!.addresses.size)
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
