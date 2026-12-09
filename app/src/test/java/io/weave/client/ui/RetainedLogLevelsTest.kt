package io.weave.client.ui

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class RetainedLogLevelsTest {
    @Test fun rollingCountsMatchFreshlyCountingTheVisibleRows() {
        val order = listOf("debug", "info", "warning", "error")
        val current = RetainedLogLevels(order)
        val rows = ArrayDeque<String>()
        val random = Random(101)
        repeat(1_000) { update ->
            if (update % 137 == 0) {
                rows.clear()
                current.reset()
            }
            repeat(random.nextInt(1, 33)) {
                val record = (order + "unknown")[random.nextInt(order.size + 1)]
                rows.addLast(record)
                current.add(record)
            }
            while (rows.size > 500) current.remove(rows.removeFirst())
            assertEquals(order.mapNotNull { level ->
                rows.count { it == level }.takeIf { it > 0 }?.let { level to it }
            }, current.snapshot())
        }
    }
}
