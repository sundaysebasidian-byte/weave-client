package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class CheckpointNodeIdentityTest {
    @Test fun legacyIdsArePreservedByUniqueRuntimeNameAndNotByCurrentOrder() {
        val old = listOf(StoredNode("old-a", "A", "VMESS"), StoredNode("old-b", "B", "socks5"))
        val candidate = listOf(ParsedNode("B", "socks5"), ParsedNode("A", "vmess"))
        assertEquals(listOf("old-b", "old-a"), restoreCheckpointNodeIds(old, candidate).map(StoredNode::id))
    }

    @Test fun ambiguousRuntimeNamesAreRejectedEvenAcrossProtocolsOrIdenticalLabels() {
        val old = listOf(StoredNode("a", "Shared", "vmess"), StoredNode("b", "Shared", "socks5"))
        for (other in listOf("vmess", "socks5")) {
            val error = assertThrows(IllegalStateException::class.java) {
                restoreCheckpointNodeIds(old, listOf(ParsedNode("Shared", "vmess"), ParsedNode("Shared", other)))
            }
            assertEquals("恢复点含同名节点，无法安全恢复节点引用", error.message)
        }
        assertThrows(IllegalStateException::class.java) {
            restoreCheckpointNodeIds(old.take(1), listOf(ParsedNode("Shared", "vmess"), ParsedNode("Shared", "socks5")))
        }
    }

    @Test fun incompleteOrDuplicateHistoricalIdsCannotBeReused() {
        val candidate = listOf(ParsedNode("A", "vmess"), ParsedNode("B", "socks5"))
        val duplicateId = listOf(StoredNode("a", "A", "vmess"), StoredNode("a", "B", "socks5"))
        val wrongProtocol = listOf(StoredNode("a", "A", "ss"), StoredNode("b", "B", "socks5"))
        val mismatchedName = listOf(StoredNode("a", "Other", "vmess"), StoredNode("b", "B", "socks5"))
        for (old in listOf(duplicateId, wrongProtocol, mismatchedName, duplicateId.take(1))) {
            assertThrows(IllegalStateException::class.java) { restoreCheckpointNodeIds(old, candidate) }
        }
    }
}
