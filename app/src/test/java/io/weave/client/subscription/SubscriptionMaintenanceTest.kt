package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class SubscriptionMaintenanceTest {
    @Test fun renewedPlanThatExpiredBetweenPollsNotifiesOnlyOnce() {
        val notices = mutableListOf<SubscriptionAlert>()
        val alert = SubscriptionAlert(QuotaPressure.OK, SubscriptionAlert.ExpiryAlert.EXPIRED, 300)
        fun post(value: SubscriptionAlert): Boolean = notices.add(value)
        val key = alert.deliver("OK:EXPIRED:100", ::post)
        assertEquals("OK:EXPIRED:300", key)
        assertEquals(key, alert.deliver(key, ::post))
        assertEquals(listOf(alert), notices)
    }

    @Test fun fullLegacyRuleTailRetainsNodesAndRejectsMalformedEntries() {
        val first = mapOf("name" to "London", "type" to "ss")
        val tail = List(3000) { "DOMAIN,host$it.example,Proxy,no-resolve" } + "MATCH,DIRECT"
        assertEquals(listOf(first), ClashYamlCodec.nodes(mapOf("proxies" to (listOf(first) + tail))))
        for (bad in listOf("DOMAIN,,Proxy", "DOMAIN, ,Proxy", "DOMAIN,host", "FINAL,DIRECT,", "MATCH,\nDIRECT")) {
            assertThrows(SubscriptionImportException::class.java) {
                ClashYamlCodec.nodes(mapOf("proxies" to (listOf(first) + tail + bad)))
            }
        }
    }
}
