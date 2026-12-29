package io.weave.client.subscription.convert

import io.weave.client.subscription.SubscriptionImportException
import io.weave.client.subscription.SubscriptionPayloadParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger

class WireGuardPeerReservedBoundaryTest {
    @Test fun overflowAndFractionalReservedBytesNeverTruncate() {
        for (bad in listOf<Number>(4294967297L, 1.9, Double.NaN, BigInteger("4294967297"), BigDecimal("1.0000000000000000001"))) {
            assertEquals("invalid byte $bad", emptyList<Int>(), WireGuard.reserved(listOf(bad, 2, 3)))
        }
    }

    @Test fun exactReservedBytesKeepExistingFormats() {
        assertEquals(listOf(0, 255, 12), WireGuard.reserved(listOf(0, 255L, 12.0)))
        assertEquals(listOf(1, 2, 3), WireGuard.reserved("1,2,3"))
        assertEquals(listOf(1, 2, 3), WireGuard.reserved("[1,2,3]"))
        assertEquals(listOf(1, 2, 3), WireGuard.reserved("AQID"))
        assertEquals(emptyList<Int>(), WireGuard.reserved(listOf(256, 2, 3)))
    }

    private fun settings(peer: WireGuard.Peer) = WireGuard.Settings("synthetic-private", listOf("172.16.0.2/32"), listOf(
        WireGuard.Peer("first.example", 51820, "synthetic-public"), peer
    ))

    @Test fun everyMultiPeerPortMustBeUsable() {
        for (bad in listOf(0, -1, 65536)) {
            assertEquals(SkipReason.INCOMPLETE, assertThrows(NodeRejected::class.java) {
                WireGuard.node("multiple", settings(WireGuard.Peer("second.example", bad, "synthetic-public2")))
            }.reason)
        }
    }

    @Test fun strippedHostMayNotDisappearInMultiPeerMap() {
        for (bad in listOf("[]", "[ ]")) assertThrows(NodeRejected::class.java) {
            WireGuard.node("multiple", settings(WireGuard.Peer(bad, 51821, "synthetic-public2")))
        }
    }

    @Test fun validMultiPeerRetainsOrderEndpointAndAllowedRoutes() {
        val node=WireGuard.node("multiple", settings(WireGuard.Peer("[2001:db8::2]", 65535, "synthetic-public2", allowed=listOf("10.0.0.0/8"))))
        val peers=node.toMap()["peers"] as List<*>
        assertEquals(2, peers.size)
        assertEquals("first.example", (peers[0] as Map<*, *>)["server"])
        val second=peers[1] as Map<*, *>
        assertEquals("2001:db8::2", second["server"]); assertEquals(65535, second["port"]); assertEquals(listOf("10.0.0.0/8"), second["allowed-ips"])
    }

    private fun document(port:Int) = """{"endpoints":[{"type":"wireguard","tag":"wg","address":["172.16.0.2/32"],"private_key":"synthetic-private","peers":[{"address":"first.example","port":51820,"public_key":"synthetic-public"},{"address":"second.example","port":$port,"public_key":"synthetic-public2"}]}]}"""
    @Test fun actualSubscriptionParserRejectsMalformedSecondPeer() {
        assertThrows(SubscriptionImportException::class.java) { SubscriptionPayloadParser().normalizeForMihomo(document(65536)) }
        val valid=SubscriptionPayloadParser().parse(document(51821)); assertEquals(1,valid.nodeCount); assertTrue(valid.protocols.contains("wireguard"))
    }
}
