package io.weave.client.core.diagnostics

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
}
