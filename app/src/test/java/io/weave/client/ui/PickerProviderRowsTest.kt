package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PickerProviderRowsTest {
    @Test fun updatedRanksReuseTheScopedRowsWithoutReadingTheCatalogAgain() {
        var reads = 0
        val nodes = object : AbstractList<ProxyNode>() {
            override val size = 4096
            override fun get(index: Int): ProxyNode {
                reads++
                return ProxyNode("$index", "Node $index", "", if (index % 64 == 0) "selected" else "another", "ss", null)
            }
        }
        val owner = PickerProviderRows(nodes, "selected")
        val first = owner.get {}
        repeat(20) { assertSame(first, owner.get {}) }
        assertEquals((0 until 4096 step 64).map(Int::toString), first.map { it.id })
        assertEquals(4096, reads)
        assertSame(nodes, PickerProviderRows(nodes, null).get { error("No filter when unscoped") })
    }

    @Test fun cancelledFilterIsNotCached() {
        var reads = 0
        val nodes = object : AbstractList<ProxyNode>() {
            override val size = 300
            override fun get(index: Int): ProxyNode {
                reads++
                return ProxyNode("$index", "Node $index", "", "selected", "ss", null)
            }
        }
        val owner = PickerProviderRows(nodes, "selected")
        var checks = 0
        val failure = runCatching {
            owner.get { if (++checks == 2) throw CancellationException("cancel before publication") }
        }.exceptionOrNull()
        assertEquals(CancellationException::class.java, failure?.javaClass)
        assertEquals(129, reads)
        assertEquals(300, owner.get {}.size)
        assertEquals(429, reads)
    }
}
