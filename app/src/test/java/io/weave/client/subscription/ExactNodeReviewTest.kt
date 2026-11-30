package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class ExactNodeReviewTest {
    private val a = mapOf("name" to "a", "type" to "socks5", "server" to "fixture.invalid", "port" to 1000,
        "username" to "a", "password" to "not-a-secret")
    @Test fun groupsOnlySelfContainedExactWireParametersAndKeepsEveryOrigin() {
        val scan = ExactNodeReview()
        scan.add("s1","first",a)
        scan.add("s1","first",a + ("name" to "another"))
        assertTrue(scan.report(false).groups.isEmpty())
        scan.add("s2","second", (a + ("name" to "b")).entries.reversed().associate { it.key to it.value })
        listOf("password" to "different", "username" to "other", "udp" to true, "port" to "1000", "tls" to false)
            .forEach { scan.add("s3", "third", a + it) }
        val r = scan.report(false)
        assertEquals(listOf("a", "another", "b"), r.groups.single().map { it.nodeLabel })
        assertFalse(r.toString().contains("not-a-secret"))
        assertFalse(r.toString().contains("fixture.invalid"))
    }
    @Test fun distinctKeysStaySeparateAfterARejectedPartialRow() {
        val scan = ExactNodeReview()
        repeat(1000) { scan.add("first","one",a + ("port" to it)) }
        scan.add("skipped","two",a + ("password" to "x".repeat(3000)))
        repeat(1000) { scan.add("second","two",a + ("port" to it)) }
        val result = scan.report(false)
        assertEquals(1000,result.groups.size)
        assertTrue(result.groups.all { it.size == 2 })
        assertEquals(1,result.skipped)
    }

    @Test fun unknownFieldsAndReferencesAlwaysRemainSeparateAndLimitsHold() {
        val scan = ExactNodeReview()
        for (id in listOf("1","2")) {
            scan.add(id,id,a + ("dialer-proxy" to "other"))
            scan.add(id,id,a + ("password" to "x".repeat(2049)))
            scan.add(id,id,a + ("tls" to mapOf("context" to "local")))
        }
        assertEquals(6,scan.report(false).skipped)
        repeat(ExactNodeReview.MAX_NODES + 10) { scan.add("same","same",a) }
        assertEquals(ExactNodeReview.MAX_NODES,scan.report(true).examined)
        assertTrue(scan.report(true).truncated)
        assertTrue(scan.report(true).groups.isEmpty())
    }
}
