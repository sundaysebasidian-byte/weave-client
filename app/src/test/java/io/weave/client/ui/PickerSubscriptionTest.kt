package io.weave.client.ui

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
}
