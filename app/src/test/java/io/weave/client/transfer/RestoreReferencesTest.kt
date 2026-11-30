package io.weave.client.transfer

import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import org.junit.Assert.*
import org.junit.Test

class RestoreReferencesTest {
    @Test fun previewCapacityMatchesTheStoreAndStopsAtFirstExcess() {
        val limit = io.weave.client.routing.RuleSetParser.MAX_TOTAL_ENTRIES
        requireBackupRuleCapacity(sequenceOf(limit / 2, limit - limit / 2))
        assertThrows(IllegalArgumentException::class.java) {
            requireBackupRuleCapacity(sequence { yield(limit); yield(1); error("not reached") })
        }
    }

    @Test fun directOnlyRestoresDoNotReadEncryptedCatalogues() {
        validateRestoreReferences(emptyList(), sequenceOf(RouteTarget(RouteKind.DIRECT, ""), RouteTarget(RouteKind.BLOCK, "")),
            { error("unexpected subscription read") }, { error("unexpected node read") }, { "invalid" })
    }

    @Test fun sharedReferencesReadEachCatalogueOnceAndMissingReferencesStillFail() {
        var subs = 0
        var nodes = 0
        val auto = RouteTarget(RouteKind.AUTO, "", subscriptionId = "source")
        val fixed = RouteTarget(RouteKind.FIXED, "", subscriptionId = "source", nodeId = "node")
        validateRestoreReferences(emptyList(), sequenceOf(auto, fixed, auto, fixed), { subs++; setOf("source") },
            { nodes++; listOf(ProxyNode("node", "fixture", "", "source", "fixture", null)) }, { "invalid" })
        assertEquals(1, subs)
        assertEquals(1, nodes)
        assertThrows(IllegalArgumentException::class.java) {
            validateRestoreReferences(emptyList(), sequenceOf(fixed), { error("unused") }, { emptyList() }, { "invalid" })
        }
    }
}
