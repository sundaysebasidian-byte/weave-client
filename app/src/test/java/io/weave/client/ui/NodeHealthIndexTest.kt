package io.weave.client.ui

import io.weave.client.core.engine.NodeHealthSnapshot
import org.junit.Assert.*
import org.junit.Test

class NodeHealthIndexTest {
    @Test fun largeIndexPreservesUniqueInstancesAndEveryAmbiguousRawName() {
        val rows = List(8192) { i ->
            NodeHealthSnapshot(if (i % 2 == 0) "shared ${i % 30}" else "unique $i", "ss", i)
        }
        val index = NodeHealthIndex(rows)
        for ((i, row) in rows.withIndex()) {
            if (i % 2 == 0) assertNull(index[row.name]) else assertSame(row, index[row.name])
        }
    }

    @Test fun `decorative labels cannot share measurements`() {
        val first = NodeHealthSnapshot("🇯🇵 JP-1", "http", 30)
        val second = NodeHealthSnapshot("🇺🇸 JP-1", "http", 250)
        val index = NodeHealthIndex(listOf(first, second))
        assertEquals(first, index[first.name])
        assertEquals(second, index[second.name])
        assertNull(index["JP-1"])
        assertNull(index["unknown"])
    }

    @Test fun `ambiguous raw names do not fabricate results`() {
        val index = NodeHealthIndex(listOf(
            NodeHealthSnapshot("JP-1", "http", 30),
            NodeHealthSnapshot("JP-1", "http", 200),
        ))
        assertNull(index["JP-1"])
    }

    @Test fun `additional collisions remain ambiguous without affecting other names`() {
        val original = NodeHealthSnapshot("duplicate", "http", 30)
        val unique = NodeHealthSnapshot("Unique", "http", 40)
        val caseVariant = NodeHealthSnapshot("Duplicate", "http", 50)
        val index = NodeHealthIndex(listOf(original, unique, caseVariant, original, original))
        assertNull(index["duplicate"])
        assertSame(unique, index["Unique"])
        assertSame(caseVariant, index["Duplicate"])
        assertNull(NodeHealthIndex(emptyList())["duplicate"])
    }
}
