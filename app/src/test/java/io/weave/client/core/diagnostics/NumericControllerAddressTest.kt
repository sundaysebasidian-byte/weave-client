package io.weave.client.core.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class NumericControllerAddressTest {
    @Test fun strictlyNumericAddressesOnly() {
        assertEquals(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), numericControllerAddress("127.0.0.1"))
        assertEquals(InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 }), numericControllerAddress("::1"))
        for (bad in listOf("localhost", "999.0.0.1", "0127.0.0.1", "127.1", "127.0.0.1.", "2001:::1", "2001::1::", "fe80::1%tun0", "[::1]")) {
            assertNull(bad, numericControllerAddress(bad))
        }
    }

    @Test fun malformedMatchingFlowCannotProveProxy() {
        fun row(ip: String) = JSONObject().put("metadata", JSONObject().put("type", "Tun")
            .put("network", "tcp").put("sourcePort", 1234).put("destinationPort", 443)
            .put("destinationIP", ip)).put("chains", JSONArray().put("weave:example"))
        val destination = requireNotNull(numericControllerAddress("::1"))
        assertTrue(PrivateCoreConnections.proxyFlow(JSONArray().put(row("0:0:0:0:0:0:0:1")), 1234, destination, 443))
        assertFalse(PrivateCoreConnections.proxyFlow(JSONArray().put(row("2001:::1")).put(row("::1")), 1234, destination, 443))
        assertFalse(PrivateCoreConnections.proxyFlow(JSONArray().put(row("::1")).put(row("::1")), 1234, destination, 443))
    }
}
