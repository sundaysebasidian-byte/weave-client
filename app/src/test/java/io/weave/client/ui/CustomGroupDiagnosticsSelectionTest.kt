package io.weave.client.ui

import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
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
}
