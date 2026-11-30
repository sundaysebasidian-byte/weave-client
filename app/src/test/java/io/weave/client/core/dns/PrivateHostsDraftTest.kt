package io.weave.client.core.dns

import org.junit.Assert.*
import org.junit.Test

class PrivateHostsDraftTest {
    @Test fun previewsOnlyCountsAndAnExactErrorLine() {
        val r = PrivateHostsDraft.parse("DB.test 10.1.2.3\nlab.home.arpa https://[fd12::1]/dns-query")
        assertEquals(PrivateHostsDraft(1,1),r)
        assertFalse(r.toString().contains("DB"))
        assertEquals(0,PrivateHostsDraft.parse("").count)
        val error = assertThrows(PrivateHostsDraft.Invalid::class.java) {
            PrivateHostsDraft.parse("nas.test 10.1.2.3\nNAS.test. 172.16.0.1")
        }
        assertEquals(2,error.line)
        assertNull(error.message)
    }

    @Test fun refusesPublicEndpointsWildcardsAndResolverOptions() {
        for (input in listOf("example.com 10.0.0.1","*.home.arpa 10.0.0.1","nas.test 192.168.0.01","nas.test ::1",
            "nas.test 172.32.0.1","nas.test ::ffff:10.1.2.3","nas.test https://10.1.2.3:99999/dns-query",
            "nas.test https://10.1.2.3/dns-query?token=abc","nas.test tls://4.3.2.1","nas.test tls://resolver.test",
            "nas.test tls://10.0.0.1/dns-query","nas.test tls://u:p@10.1.2.3",
        )) assertThrows(input,PrivateHostsDraft.Invalid::class.java) { PrivateHostsDraft.parse(input) }
        assertEquals(1,PrivateHostsDraft.parse("nas.test 172.31.255.255").staticCount)
        assertEquals(1,PrivateHostsDraft.parse("lab.test tls://[fc00::1]:853").resolverCount)
    }

    @Test fun rejectsOversizeDrafts() {
        fun listing(n: Int) = (1..n).joinToString("\n") { "h$it.test 10.0.0.1" }
        assertEquals(32,PrivateHostsDraft.parse(listing(32)).count)
        assertThrows(PrivateHostsDraft.Invalid::class.java) { PrivateHostsDraft.parse(listing(33)) }
        assertThrows(PrivateHostsDraft.Invalid::class.java) { PrivateHostsDraft.parse(" ".repeat(8193)) }
    }
}
