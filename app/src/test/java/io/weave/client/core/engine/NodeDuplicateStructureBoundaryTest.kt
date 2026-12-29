package io.weave.client.core.engine

import org.junit.Assert.*
import org.junit.Test

class NodeDuplicateStructureBoundaryTest {
    private fun node(name: String, field: Any?) = linkedMapOf<String, Any?>(
        "name" to name, "type" to "trojan", "server" to "edge.example", "port" to 443,
        "password" to "synthetic", "ws-opts" to mapOf("headers" to field)
    )
    private fun count(a: Map<String, Any?>, b: Map<String, Any?>) =
        NodeDuplicates.find(listOf("a" to listOf(a), "b" to listOf(b))).size
    @Test fun nonNullLiteralDoesNotCollapseAnExplicitNullOption() {
        assertEquals(0, count(node("one", mapOf("X-Test" to null)), node("two", mapOf("X-Test" to "null"))))
        assertEquals(0, count(node("one", listOf(null)), node("two", listOf("null"))))
    }
    @Test fun nestedMapKeysCannotSpliceOtherEntriesIntoTheFingerprint() {
        assertEquals(0, count(node("one", mapOf("A=1:x,B" to "z")), node("two", mapOf("A" to "x", "B" to "z"))))
    }
    @Test fun topLevelMapKeysCannotSpliceOtherEntriesIntoTheFingerprint() {
        assertEquals(0, count(node("one", emptyMap<String, String>()) + ("A=1:x,B" to "z"),
            node("two", emptyMap<String, String>()) + ("A" to "x") + ("B" to "z")))
    }
    @Test fun genuineDuplicatesStillMatchAcrossProvidersWithoutChangingScalarNormalization() {
        val left = node("one", linkedMapOf("X-Test" to listOf(null, 443, "a,1:b"), "Host" to "a"))
        val right = node("two", linkedMapOf("Host" to "a", "X-Test" to listOf(null, "443", "a,1:b")))
        assertEquals(1, count(left, right))
        assertEquals(1, count(node("one", mapOf("X-Test" to "null")), node("two", mapOf("X-Test" to "null"))))
        assertEquals(1, count(node("one", mapOf("X-Test" to null)), node("two", mapOf("X-Test" to null))))
        assertTrue(NodeDuplicates.find(listOf("a" to listOf(left, right))).isEmpty())
    }
}
