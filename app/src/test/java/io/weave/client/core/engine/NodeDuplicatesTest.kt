package io.weave.client.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeDuplicatesTest {
    private fun node(name: String, vararg more: Pair<String, Any?>) =
        linkedMapOf<String, Any?>("name" to name, "type" to "trojan", "server" to "edge.example", "port" to 443, "password" to "made-up") + more
    private fun find(vararg subscriptions: Pair<String, List<Map<String, Any?>>>) =
        NodeDuplicates.find(subscriptions.toList()).map { listOf(it.keptSubscription, it.keptName, it.subscription, it.name) }

    @Test fun theSameServerUnderAnotherNameIsFoundOnceAndTheFirstSubscriptionWins() {
        val reordered = node("Zwei", "ws-opts" to mapOf("path" to "/", "headers" to mapOf("Host" to "a"))).entries.reversed().associate { it.key to it.value }
        val original = node("One", "ws-opts" to mapOf("headers" to mapOf("Host" to "a"), "path" to "/"))
        assertEquals(listOf(listOf("a", "One", "b", "Zwei"), listOf("a", "One", "c", "Drei")),
            find("a" to listOf(original), "b" to listOf(reordered), "c" to listOf(reordered + ("name" to "Drei") + ("port" to "443"))))
    }

    @Test fun anyDifferentParameterKeepsBoth() {
        for (other in listOf("password" to "other", "port" to 444, "sni" to "edge.example", "udp" to true, "alpn" to listOf("h2")))
            assertTrue(other.toString(), find("a" to listOf(node("One")), "b" to listOf(node("Two", other))).isEmpty())
        // Values that would read the same when simply joined.
        assertTrue(find("a" to listOf(node("One", "alpn" to listOf("a,1:b"))), "b" to listOf(node("Two", "alpn" to listOf("a", "b")))).isEmpty())
    }

    @Test fun oneSubscriptionMayRepeatItselfAndDialersAreNotCompared() {
        assertTrue(find("a" to listOf(node("One"), node("Two"))).isEmpty())
        val chained = node("One", "dialer-proxy" to "Entry")
        assertTrue(find("a" to listOf(chained), "b" to listOf(chained)).isEmpty())
        val local = node("One", "state-dir" to "x")
        assertEquals(1, find("a" to listOf(local), "b" to listOf(local + ("state-dir" to "y"))).size)
    }

    @Test fun emptyOrSingleProviderNeverOmitsAnyNodeButDifferentProvidersStillCan() {
        assertTrue(find().isEmpty())
        assertTrue(find("a" to emptyList()).isEmpty())
        val repeated = List(192) { node("entry-$it", "nested" to mapOf("name" to "inside")) }
        assertTrue(find("a" to repeated).isEmpty())
        assertTrue(find("a" to repeated, "a" to repeated).isEmpty())
        assertEquals(listOf(listOf("a", "entry-0", "b", "entry-0")),
            find("a" to repeated, "b" to listOf(repeated.first())))
        assertTrue(find("a" to listOf(node("dialer", "dialer-proxy" to "local")),
            "b" to listOf(node("other"))).isEmpty())
    }

    @Test fun topLevelIgnoredFieldsDoNotHideDifferentNestedParameters() {
        val original = node("A", "state-dir" to "old",
            "nested" to linkedMapOf("name" to "inside", "state-dir" to "nested-path", "list" to listOf(null, "a,1:b", 443)))
        val reordered = original.entries.reversed().associate { it.key to it.value } +
            ("name" to "B") + ("state-dir" to "new")
        val changedNested = reordered + ("nested" to linkedMapOf("state-dir" to "different",
            "name" to "inside", "list" to listOf(null, "a,1:b", "443")))
        assertEquals(listOf(listOf("a", "A", "b", "B")),
            find("a" to listOf(original), "b" to listOf(reordered), "c" to listOf(changedNested)))
    }
}
