package io.weave.client.ui

import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.Subscription
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PickerSubscriptionTest {
    @Test fun overviewNeverScansItsSubscriptionCatalog() {
        val rows = object : AbstractList<Subscription>() {
            override val size = 256
            override fun get(index: Int): Subscription = error("No provider selected")
        }
        assertNull(selectedPickerSubscription(rows, null))
    }

    @Test fun onlyAnExactProviderWithRuntimeContentCanBeSelected() {
        val metadata = Subscription("p", "Metadata", 10, hasRuntimePayload = false)
        val shown = metadata.copy(name = "Content", hasRuntimePayload = true)
        val other = shown.copy(id = "q")
        assertSame(shown, selectedPickerSubscription(listOf(other, metadata, shown), "p"))
        assertNull(selectedPickerSubscription(listOf(metadata, other), "p"))
        assertNull(selectedPickerSubscription(listOf(shown, other), "P"))
    }

    @Test fun quickPickerUsesOnlyTheUnambiguousUsableProvider() {
        val first = Subscription("first", "One", 2)
        val other = first.copy(id = "other")
        val disabled = first.copy(enabled = false)
        val missing = first.copy(hasRuntimePayload = false)
        val target = RouteTarget(RouteKind.FIXED, "Existing node", first.id, "node")

        assertSame(other, initialExitSubscription(listOf(disabled, missing, other), null))
        assertNull(initialExitSubscription(listOf(first, other), null))
        assertSame(first, initialExitSubscription(listOf(other, first), target))
        assertSame(first, initialExitSubscription(listOf(other, first), target.copy(kind = RouteKind.AUTO)))
        assertNull(initialExitSubscription(listOf(other), target))
        assertNull(initialExitSubscription(listOf(disabled, other), target))
        assertNull(initialExitSubscription(listOf(missing, other), target))
        assertNull(initialExitSubscription(listOf(first), target.copy(label = INVALID_EXIT_LABEL)))
        for (kind in listOf(RouteKind.GROUP, RouteKind.DIRECT, RouteKind.BLOCK)) {
            assertNull(initialExitSubscription(listOf(first), target.copy(kind = kind)))
        }
    }
}
