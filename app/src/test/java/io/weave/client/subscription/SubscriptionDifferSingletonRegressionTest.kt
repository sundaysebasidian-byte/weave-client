package io.weave.client.subscription

import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionDifferSingletonRegressionTest {
    @Test fun singletonCanBeConsumedOnlyOnceAndPromotedCountsRemainExact() {
        val previous = listOf(
            StoredNode("1","One","vless"),
            StoredNode("2"," One "," VLESS "),
            StoredNode("3","Same","http"),
            StoredNode("4"," Same ","HTTP"),
            StoredNode("5"," SAME ","http"),
            StoredNode("6","Same","ss"),
        )
        val candidate = listOf(ParsedNode("One","vless"), ParsedNode("Same","http"),
            ParsedNode(" Same "," HTTP "), ParsedNode("Same","ss"))
        assertEquals(SubscriptionDiff(0,2,4,1), SubscriptionDiffer.compare(previous,candidate))
    }
    @Test fun olderNumberedNamesKeepOriginalOccurrenceContract() {
        val previous = listOf(StoredNode("1","N","ss"),StoredNode("2","N","ss"),
            StoredNode("3","N (2)","ss"))
        val candidate = listOf(ParsedNode("N","ss"),ParsedNode("N (2)","ss"),ParsedNode("N (3)","ss"))
        assertEquals(SubscriptionDiff(0,0,3,0), SubscriptionDiffer.compare(previous,candidate))
    }
}
