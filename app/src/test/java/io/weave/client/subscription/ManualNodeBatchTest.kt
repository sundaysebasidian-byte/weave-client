package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class ManualNodeBatchTest {
    private fun row(id: String, name: String) = ManualBatchRow(id,"node-$id",name,null,"g","e",0)
    @Test fun previewIsDeterministicAndChangesNoIdentity() {
        val rows = listOf(row("z","First"),row("a","Second"))
        assertEquals(mapOf("z" to "Work 01","a" to "Work 02"), ManualNodeBatch.names(rows, "Work"))
        assertEquals(mapOf("z" to "First","a" to "Second"), ManualNodeBatch.names(rows, null))
        assertEquals(listOf("node-z","node-a"), rows.map { it.nodeId })
    }
    @Test fun ambiguousUnsafeOrOversizedEditsAreRejected() {
        for (rows in listOf(emptyList(), listOf(row("a","A"),row("a","B")), (0..64).map { row("$it","A") })) {
            assertThrows(IllegalArgumentException::class.java) { ManualNodeBatch.names(rows, "Work") }
        }
        for (prefix in listOf("  ", "a\nb", "\u202Eevil", "x".repeat(33))) {
            assertThrows(IllegalArgumentException::class.java) { ManualNodeBatch.names(listOf(row("a","A")), prefix) }
        }
    }
}
