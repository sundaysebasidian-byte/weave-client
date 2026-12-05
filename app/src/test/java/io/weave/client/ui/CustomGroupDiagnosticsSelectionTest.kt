package io.weave.client.ui

import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomGroupDiagnosticsSelectionTest {
    private val first = NodeRef("s", "first")
    private val second = NodeRef("s", "second")
    private val saved = CustomProxyGroup(name = "Group", members = listOf(first, second),
        strategy = CustomGroupStrategy.FAILOVER, entry = NodeRef("s", "entry"))

    @Test fun reorderingFailoverMembersHidesEvidenceFromThePreviousSelection() {
        assertFalse(saved.matchesDraftExitSelection(saved.strategy, linkedSetOf(second, first)))
    }

    @Test fun changingStrategyHidesSavedEvidenceUntilTheOriginalDraftIsRestored() {
        val original = linkedSetOf(first, second)
        assertFalse(saved.matchesDraftExitSelection(CustomGroupStrategy.LOAD_BALANCE, original))
        assertTrue(saved.matchesDraftExitSelection(saved.strategy, original))
        assertFalse(saved.matchesDraftExitSelection(saved.strategy, setOf(first)))
    }

    @Test fun savedEvidenceNeverFollowsAnEditedDraftWithTheSameLabelsOrNodeIds() {
        val twins = listOf(NodeRef("first", "same"), NodeRef("second", "same"), NodeRef("second", "other"))
        for (seed in 0..95) {
            val random = kotlin.random.Random(seed)
            val original = twins.shuffled(random)
            val strategy = CustomGroupStrategy.entries.random(random)
            val group = saved.copy(members = original, strategy = strategy)
            for (candidateStrategy in CustomGroupStrategy.entries) {
                for (variant in listOf(original, original.reversed(), original.dropLast(1), emptyList())) {
                    assertEquals(strategy == candidateStrategy && variant == original,
                        group.matchesDraftExitSelection(candidateStrategy, variant.toCollection(linkedSetOf())))
                }
            }
            val membership = original.toCollection(linkedSetOf())
            for (chained in listOf(false, true)) for (chosen in twins + listOf(null, NodeRef("new", "same"))) {
                val expected = original.filterNot { chained && it == chosen }
                assertEquals(expected, customGroupDraftMembers(membership, chosen, chained).toList())
                assertEquals(original, membership.toList())
            }
        }
    }
}
