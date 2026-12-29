package io.weave.client.subscription
import org.junit.Assert.*
import org.junit.Test

class UsageHeaderFieldBoundaryTest {
    @Test fun mixedSeparatorsAndStrictCountersRetainLastValidFieldsAndWhitespace() {
        assertEquals(SubscriptionUsage(7, 2, 19, 42), SubscriptionUsage.parse(";;;  UPLOAD =7, download=2; TOTAL=19, unknown=a=b;;; ", true, 42))
        assertNull(SubscriptionUsage.parse("upload=7,download=2,total=19,UPLOAD=6", true))
        assertEquals(SubscriptionUsage(7, 2, 19, null), SubscriptionUsage.parse("=ignored;upload=7;download=2;total=19; expire=0;expire=broken;;"))
        assertEquals(SubscriptionUsage(7, 0, 19, null, true), SubscriptionUsage.parse("upload=7;download=2=3;total=19;"))
    }
    @Test fun unicodeCaseFallbackAndBoundsRemainExact() {
        for (key in listOf("EXPİRE", "EXPıRE", "ｅxpire", "expirÉ", "UPLOAＤ", "x"+0xd800.toChar())) assertNull(key, SubscriptionUsage.parse("$key=9"))
        assertEquals(SubscriptionUsage(0, 0, 0, 9), SubscriptionUsage.parse("  eXpIrE =9 "))
        val exact = "upload=1" + " ".repeat(504)
        assertEquals(1L, SubscriptionUsage.parse(exact)!!.uploadBytes)
        assertNull(SubscriptionUsage.parse(exact+";"))
    }
}
