package io.weave.client.subscription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionUsageRecognizedMaskTest {
    @Test fun strictRecognizedDuplicatesAndMalformedFieldsRemainRejected() {
        val valid = "upload=1;download=2;total=3"
        for (extra in listOf("UPLOAD=7", "download=broken", "total=0", "expire=1; EXPIRE=2", "expire=broken")) {
            assertNull(extra, SubscriptionUsage.parse("$valid;$extra", true, 9))
        }
        assertEquals(SubscriptionUsage(1, 2, 3, 9),
            SubscriptionUsage.parse("unknown=bad;$valid;unknown=7", true, 9))
        assertNull(SubscriptionUsage.parse("upload=1;total=3;expire=9", true))
        assertEquals(SubscriptionUsage(1, 2, 3, null), SubscriptionUsage.parse("$valid;expire=0", true, 9))
    }

    @Test fun lenientInvalidFieldsDoNotSetCompletenessOrEraseEarlierValues() {
        assertEquals(SubscriptionUsage(1, 2, 7, 9),
            SubscriptionUsage.parse("Upload=1; upload=bad;download=2;total=7;total=-1;expire=9;expire=broken"))
        assertEquals(SubscriptionUsage(1, 0, 7, null, incompleteCounters = true),
            SubscriptionUsage.parse("upload=1;download=bad;total=7;expire=0"))
        assertEquals(SubscriptionUsage(0, 0, 0, null), SubscriptionUsage.parse("expire=0"))
        assertNull(SubscriptionUsage.parse("unknown=1;upload=broken;total=-2"))
        assertEquals(SubscriptionUsage(0, 0, 0, null), SubscriptionUsage.parse("upload=0", false, 9))
    }
}
